import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

/// Flutter bridge to the on-device Gemma MediaPipe GenAI engine (Kotlin).
class GemmaService {
  GemmaService();

  static const MethodChannel _channel = MethodChannel(
    'dev.mortuza.localgpt/gemma',
  );

  static const EventChannel _progressChannel = EventChannel(
    'dev.mortuza.localgpt/gemma_progress',
  );

  static const String assetModelPath =
      'assets/models/gemma-3n-E2B-it-int4.task';

  bool _initialized = false;
  StreamSubscription<dynamic>? _progressSubscription;

  bool get isInitialized => _initialized;

  /// Asks Kotlin to stream-copy the bundled model (if needed) and load the engine.
  Future<void> initialize({
    void Function(double progress)? onCopyProgress,
  }) async {
    if (_initialized) {
      final ready = await _channel.invokeMethod<bool>('isReady') ?? false;
      if (ready) {
        onCopyProgress?.call(1);
        return;
      }
    }

    await _progressSubscription?.cancel();
    _progressSubscription = _progressChannel.receiveBroadcastStream().listen(
      (event) {
        if (event is num) {
          onCopyProgress?.call(event.toDouble().clamp(0, 1));
        }
      },
      onError: (Object error) {
        debugPrint('Gemma progress stream error: $error');
      },
    );

    try {
      await _channel.invokeMethod<String>('initialize');
      _initialized = true;
      onCopyProgress?.call(1);
    } on PlatformException catch (error) {
      throw GemmaException(
        error.message ?? 'Failed to initialize the local Gemma model.',
        code: error.code,
        details: error.details,
      );
    } finally {
      await _progressSubscription?.cancel();
      _progressSubscription = null;
    }
  }

  /// Generates a local model reply. Pass [imagePath] for multimodal vision.
  Future<String> generate(String prompt, {String? imagePath}) async {
    _ensureInitialized();

    try {
      final response = await _channel.invokeMethod<String>(
        'generate',
        <String, dynamic>{
          'prompt': prompt,
          if (imagePath != null && imagePath.isNotEmpty) 'imagePath': imagePath,
        },
      );

      final text = response?.trim() ?? '';
      if (text.isEmpty) {
        throw const GemmaException('The model returned an empty response.');
      }
      return text;
    } on PlatformException catch (error) {
      throw GemmaException(
        error.message ?? 'Failed to generate a response.',
        code: error.code,
        details: error.details,
      );
    }
  }

  /// Clears native conversation history while keeping the model loaded.
  Future<void> resetChat() async {
    _ensureInitialized();

    try {
      await _channel.invokeMethod<void>('resetChat');
    } on PlatformException catch (error) {
      throw GemmaException(
        error.message ?? 'Failed to reset the chat session.',
        code: error.code,
        details: error.details,
      );
    }
  }

  Future<void> close() async {
    try {
      await _channel.invokeMethod<void>('close');
    } on PlatformException catch (error) {
      debugPrint('GemmaService.close failed: ${error.message}');
    } finally {
      _initialized = false;
      await _progressSubscription?.cancel();
      _progressSubscription = null;
    }
  }

  void _ensureInitialized() {
    if (!_initialized) {
      throw const GemmaException(
        'Gemma is not initialized. Wait for the model to finish loading.',
      );
    }
  }
}

class GemmaException implements Exception {
  const GemmaException(this.message, {this.code, this.details});

  final String message;
  final String? code;
  final Object? details;

  @override
  String toString() {
    if (code == null) {
      return 'GemmaException: $message';
    }
    return 'GemmaException($code): $message';
  }
}
