import 'dart:async';
import 'dart:io';

import 'package:flutter/services.dart';
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';

/// Downloads the Gemma `.task` model via an Android foreground service
/// so progress continues (with notification) when the app is backgrounded.
class ModelDownloader {
  ModelDownloader();

  static const String modelUrl =
      'https://huggingface.co/shahariar007/gemma_model/resolve/main/gemma.task';

  static const String modelFileName = 'gemma.task';

  static const MethodChannel _channel = MethodChannel(
    'dev.mortuza.localgpt/download',
  );

  static const EventChannel _progressChannel = EventChannel(
    'dev.mortuza.localgpt/download_progress',
  );

  StreamSubscription<dynamic>? _subscription;

  Future<String> modelFilePath() async {
    final dir = await _modelsDirectory();
    return p.join(dir.path, modelFileName);
  }

  Future<bool> isModelReady() async {
    final path = await modelFilePath();
    try {
      final ready = await _channel.invokeMethod<bool>(
        'isModelReady',
        <String, dynamic>{'destPath': path},
      );
      if (ready == true) {
        return true;
      }
    } catch (_) {
      // Fall through to local file check.
    }

    final file = File(path);
    if (!await file.exists()) {
      return false;
    }
    return await file.length() > 1_000_000;
  }

  Future<Map<String, dynamic>> currentStatus() async {
    try {
      final raw = await _channel.invokeMethod<Map<dynamic, dynamic>>('getStatus');
      if (raw == null) {
        return <String, dynamic>{'status': 'idle'};
      }
      return Map<String, dynamic>.from(raw);
    } catch (_) {
      return <String, dynamic>{'status': 'idle'};
    }
  }

  /// Starts native foreground download and waits until completed/failed/cancelled.
  /// If a download is already running, attaches to its progress instead of restarting.
  Future<String> download({
    void Function(double? progress, int received, int? total)? onProgress,
  }) async {
    final path = await modelFilePath();
    if (await isModelReady()) {
      final length = await File(path).length();
      onProgress?.call(1, length, length);
      return path;
    }

    final completer = Completer<String>();
    await _subscription?.cancel();

    void handleEvent(Map<String, dynamic> map) {
      final status = (map['status'] as String?)?.toLowerCase() ?? '';
      final received = _asInt(map['received']) ?? 0;
      final total = _asInt(map['total']);
      final progressValue = map['progress'];
      final progress = progressValue is num ? progressValue.toDouble() : null;

      onProgress?.call(progress, received, total);

      if (status == 'completed') {
        final completedPath = map['path'] as String? ?? path;
        if (!completer.isCompleted) {
          completer.complete(completedPath);
        }
      } else if (status == 'failed') {
        if (!completer.isCompleted) {
          completer.completeError(
            ModelDownloadException(
              map['error'] as String? ?? 'Download failed.',
            ),
          );
        }
      } else if (status == 'cancelled') {
        if (!completer.isCompleted) {
          completer.completeError(
            const ModelDownloadException('Download cancelled.'),
          );
        }
      }
    }

    _subscription = _progressChannel.receiveBroadcastStream().listen(
      (event) {
        if (event is Map) {
          handleEvent(Map<String, dynamic>.from(event));
        }
      },
      onError: (Object error) {
        if (!completer.isCompleted) {
          completer.completeError(ModelDownloadException(error.toString()));
        }
      },
    );

    try {
      final current = await currentStatus();
      final status = (current['status'] as String?)?.toLowerCase();
      if (status == 'completed') {
        final completedPath = current['path'] as String? ?? path;
        onProgress?.call(1, _asInt(current['received']) ?? 0, _asInt(current['total']));
        return completedPath;
      }

      if (status != 'downloading') {
        await _channel.invokeMethod<void>('startDownload', <String, dynamic>{
          'url': modelUrl,
          'destPath': path,
        });
      } else {
        handleEvent(current);
      }

      return await completer.future;
    } on PlatformException catch (error) {
      throw ModelDownloadException(
        error.message ?? 'Failed to start background download.',
      );
    } finally {
      await _subscription?.cancel();
      _subscription = null;
    }
  }

  Future<void> cancel() async {
    try {
      await _channel.invokeMethod<void>('cancelDownload');
    } on PlatformException {
      // Ignore cancel races.
    }
  }

  Future<void> deleteModel() async {
    final file = File(await modelFilePath());
    if (await file.exists()) {
      await file.delete();
    }
  }

  Future<Directory> _modelsDirectory() async {
    final support = await getApplicationSupportDirectory();
    final dir = Directory(p.join(support.path, 'models'));
    if (!await dir.exists()) {
      await dir.create(recursive: true);
    }
    return dir;
  }

  int? _asInt(Object? value) {
    if (value is int) {
      return value;
    }
    if (value is num) {
      return value.toInt();
    }
    return null;
  }
}

class ModelDownloadException implements Exception {
  const ModelDownloadException(this.message);

  final String message;

  @override
  String toString() => 'ModelDownloadException: $message';
}
