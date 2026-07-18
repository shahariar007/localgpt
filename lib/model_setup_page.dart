import 'package:flutter/material.dart';
import 'package:permission_handler/permission_handler.dart';

import 'chat_page.dart';
import 'gemma_service.dart';
import 'model_downloader.dart';

/// First screen: download Gemma model (with %) then load the engine.
class ModelSetupPage extends StatefulWidget {
  const ModelSetupPage({super.key, required this.gemmaService});

  final GemmaService gemmaService;

  @override
  State<ModelSetupPage> createState() => _ModelSetupPageState();
}

class _ModelSetupPageState extends State<ModelSetupPage> {
  final ModelDownloader _downloader = ModelDownloader();

  bool _checking = true;
  bool _downloading = false;
  bool _loadingEngine = false;
  double? _progress;
  int _receivedBytes = 0;
  int? _totalBytes;
  String? _status;
  String? _error;

  @override
  void initState() {
    super.initState();
    _prepare();
  }

  Future<void> _prepare() async {
    setState(() {
      _checking = true;
      _error = null;
      _status = 'Checking for model…';
    });

    try {
      final ready = await _downloader.isModelReady();
      if (!mounted) {
        return;
      }

      if (ready) {
        await _loadEngine();
        return;
      }

      // If a foreground download is already running (app was backgrounded),
      // re-attach to its progress stream.
      final status = await _downloader.currentStatus();
      final state = (status['status'] as String?)?.toLowerCase();
      if (state == 'downloading') {
        setState(() {
          _checking = false;
          _downloading = true;
          _status = 'Resuming download progress…';
        });
        await _attachToRunningDownload();
        return;
      }

      if (state == 'completed') {
        final path = status['path'] as String? ?? await _downloader.modelFilePath();
        await _loadEngine(modelPath: path);
        return;
      }

      setState(() {
        _checking = false;
        _status = 'Gemma model is not installed yet.';
      });
    } catch (error) {
      if (!mounted) {
        return;
      }
      setState(() {
        _checking = false;
        _error = error.toString();
        _status = 'Unable to check model status.';
      });
    }
  }

  Future<void> _attachToRunningDownload() async {
    try {
      final path = await _downloader.download(
        onProgress: (progress, received, total) {
          if (!mounted) {
            return;
          }
          setState(() {
            _progress = progress;
            _receivedBytes = received;
            _totalBytes = total;
            if (progress != null) {
              final percent = (progress * 100).clamp(0, 100).toStringAsFixed(1);
              _status = 'Downloading… $percent% (continues in notification)';
            } else {
              _status = 'Downloading… ${_formatBytes(received)}';
            }
          });
        },
      );
      if (!mounted) {
        return;
      }
      setState(() {
        _downloading = false;
        _progress = 1;
        _status = 'Download complete. Loading model…';
      });
      await _loadEngine(modelPath: path);
    } catch (error) {
      if (!mounted) {
        return;
      }
      setState(() {
        _downloading = false;
        _error = error.toString();
        _status = 'Download failed.';
      });
    }
  }

  Future<void> _startDownload() async {
    final notificationStatus = await Permission.notification.request();
    if (!notificationStatus.isGranted && !notificationStatus.isLimited) {
      // Still allow download; notification may be hidden on Android 13+.
      _showSnack('Notification permission helps show download progress.');
    }

    setState(() {
      _downloading = true;
      _loadingEngine = false;
      _progress = 0;
      _receivedBytes = 0;
      _totalBytes = null;
      _error = null;
      _status =
          'Downloading in background… You can leave the app; check the notification.';
    });

    try {
      final path = await _downloader.download(
        onProgress: (progress, received, total) {
          if (!mounted) {
            return;
          }
          setState(() {
            _progress = progress;
            _receivedBytes = received;
            _totalBytes = total;
            if (progress != null) {
              final percent = (progress * 100).clamp(0, 100).toStringAsFixed(1);
              _status = 'Downloading… $percent% (continues in notification)';
            } else {
              _status = 'Downloading… ${_formatBytes(received)}';
            }
          });
        },
      );

      if (!mounted) {
        return;
      }

      setState(() {
        _downloading = false;
        _progress = 1;
        _status = 'Download complete. Loading model…';
      });

      await _loadEngine(modelPath: path);
    } catch (error) {
      if (!mounted) {
        return;
      }
      setState(() {
        _downloading = false;
        _error = error.toString();
        _status = 'Download failed.';
      });
    }
  }

  void _showSnack(String message) {
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text(message)),
    );
  }

  Future<void> _loadEngine({String? modelPath}) async {
    setState(() {
      _checking = false;
      _downloading = false;
      _loadingEngine = true;
      _error = null;
      _status = 'Loading Gemma on device…';
    });

    try {
      final path = modelPath ?? await _downloader.modelFilePath();
      await widget.gemmaService.initialize(modelPath: path);

      if (!mounted) {
        return;
      }

      Navigator.of(context).pushReplacement(
        MaterialPageRoute<void>(
          builder: (_) => ChatPage(gemmaService: widget.gemmaService),
        ),
      );
    } catch (error) {
      if (!mounted) {
        return;
      }
      setState(() {
        _loadingEngine = false;
        _error = error.toString();
        _status = 'Model load failed.';
      });
    }
  }

  void _cancelDownload() {
    _downloader.cancel();
    setState(() {
      _downloading = false;
      _status = 'Download cancelled.';
    });
  }

  String _formatBytes(int bytes) {
    if (bytes < 1024) {
      return '$bytes B';
    }
    if (bytes < 1024 * 1024) {
      return '${(bytes / 1024).toStringAsFixed(1)} KB';
    }
    if (bytes < 1024 * 1024 * 1024) {
      return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MB';
    }
    return '${(bytes / (1024 * 1024 * 1024)).toStringAsFixed(2)} GB';
  }

  @override
  Widget build(BuildContext context) {
    final colorScheme = Theme.of(context).colorScheme;
    final percentLabel = _progress == null
        ? null
        : '${(_progress! * 100).clamp(0, 100).toStringAsFixed(1)}%';

    return Scaffold(
      body: SafeArea(
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              const Spacer(),
              Icon(
                Icons.offline_bolt_rounded,
                size: 72,
                color: colorScheme.primary,
              ),
              const SizedBox(height: 20),
              Text(
                'LocalGPT',
                textAlign: TextAlign.center,
                style: Theme.of(context).textTheme.headlineMedium?.copyWith(
                      fontWeight: FontWeight.w700,
                    ),
              ),
              const SizedBox(height: 8),
              Text(
                'Download once with a notification. You can leave the app — download keeps running.',
                textAlign: TextAlign.center,
                style: Theme.of(context).textTheme.bodyLarge?.copyWith(
                      color: colorScheme.onSurfaceVariant,
                    ),
              ),
              const SizedBox(height: 32),
              if (_checking || _loadingEngine) ...[
                const Center(child: CircularProgressIndicator()),
                const SizedBox(height: 16),
                Text(
                  _status ?? '',
                  textAlign: TextAlign.center,
                ),
              ] else if (_downloading) ...[
                if (_progress != null)
                  Text(
                    percentLabel!,
                    textAlign: TextAlign.center,
                    style: Theme.of(context).textTheme.displaySmall?.copyWith(
                          fontWeight: FontWeight.bold,
                          color: colorScheme.primary,
                        ),
                  )
                else
                  Text(
                    _formatBytes(_receivedBytes),
                    textAlign: TextAlign.center,
                    style: Theme.of(context).textTheme.headlineSmall?.copyWith(
                          color: colorScheme.primary,
                        ),
                  ),
                const SizedBox(height: 16),
                LinearProgressIndicator(value: _progress),
                const SizedBox(height: 12),
                Text(
                  _status ?? 'Downloading…',
                  textAlign: TextAlign.center,
                ),
                if (_totalBytes != null) ...[
                  const SizedBox(height: 4),
                  Text(
                    '${_formatBytes(_receivedBytes)} / ${_formatBytes(_totalBytes!)}',
                    textAlign: TextAlign.center,
                    style: Theme.of(context).textTheme.bodySmall?.copyWith(
                          color: colorScheme.onSurfaceVariant,
                        ),
                  ),
                ],
                const SizedBox(height: 20),
                OutlinedButton(
                  onPressed: _cancelDownload,
                  child: const Text('Cancel'),
                ),
              ] else ...[
                Text(
                  _status ?? 'Model required',
                  textAlign: TextAlign.center,
                ),
                const SizedBox(height: 8),
                Text(
                  'Source: Hugging Face\ngemma.task',
                  textAlign: TextAlign.center,
                  style: Theme.of(context).textTheme.bodySmall?.copyWith(
                        color: colorScheme.onSurfaceVariant,
                      ),
                ),
                const SizedBox(height: 24),
                FilledButton.icon(
                  onPressed: _startDownload,
                  icon: const Icon(Icons.download_rounded),
                  label: const Text('Download model'),
                ),
              ],
              if (_error != null) ...[
                const SizedBox(height: 20),
                Container(
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: colorScheme.errorContainer,
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: Text(
                    _error!,
                    style: TextStyle(color: colorScheme.onErrorContainer),
                  ),
                ),
                const SizedBox(height: 12),
                TextButton(
                  onPressed: _downloading ? null : _prepare,
                  child: const Text('Retry'),
                ),
              ],
              const Spacer(),
            ],
          ),
        ),
      ),
    );
  }
}
