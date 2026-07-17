import 'dart:io';

import 'package:flutter/material.dart';
import 'package:image_picker/image_picker.dart';
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';
import 'package:permission_handler/permission_handler.dart';
import 'package:speech_to_text/speech_to_text.dart';

import 'gemma_service.dart';
import 'message.dart';
import 'widgets/chat_input_bar.dart';
import 'widgets/message_bubble.dart';
import 'widgets/typing_indicator.dart';

class ChatPage extends StatefulWidget {
  const ChatPage({super.key, required this.gemmaService});

  final GemmaService gemmaService;

  @override
  State<ChatPage> createState() => _ChatPageState();
}

class _ChatPageState extends State<ChatPage> {
  final TextEditingController _inputController = TextEditingController();
  final ScrollController _scrollController = ScrollController();
  final List<ChatMessage> _messages = <ChatMessage>[];
  final ImagePicker _imagePicker = ImagePicker();
  final SpeechToText _speech = SpeechToText();

  bool _isModelReady = false;
  bool _isInitializing = true;
  bool _isGenerating = false;
  bool _isListening = false;
  bool _speechReady = false;
  double _copyProgress = 0;
  String? _initError;
  String? _pendingImagePath;

  @override
  void initState() {
    super.initState();
    _bootstrap();
    _initSpeech();
  }

  @override
  void dispose() {
    _speech.stop();
    _inputController.dispose();
    _scrollController.dispose();
    super.dispose();
  }

  Future<void> _bootstrap() async {
    setState(() {
      _isInitializing = true;
      _initError = null;
      _copyProgress = 0;
    });

    try {
      await widget.gemmaService.initialize(
        onCopyProgress: (progress) {
          if (!mounted) {
            return;
          }
          setState(() => _copyProgress = progress);
        },
      );

      if (!mounted) {
        return;
      }

      setState(() {
        _isModelReady = true;
        _isInitializing = false;
      });
    } catch (error) {
      if (!mounted) {
        return;
      }
      setState(() {
        _isInitializing = false;
        _isModelReady = false;
        _initError = error.toString();
      });
      _showErrorDialog(
        title: 'Model load failed',
        message: error.toString(),
      );
    }
  }

  Future<void> _initSpeech() async {
    final available = await _speech.initialize(
      onError: (error) {
        if (!mounted) {
          return;
        }
        setState(() => _isListening = false);
        _showSnackBar('Voice error: ${error.errorMsg}');
      },
      onStatus: (status) {
        if (!mounted) {
          return;
        }
        if (status == 'done' || status == 'notListening') {
          setState(() => _isListening = false);
        }
      },
    );
    if (mounted) {
      setState(() => _speechReady = available);
    }
  }

  Future<void> _sendMessage() async {
    if (_isListening) {
      await _speech.stop();
      setState(() => _isListening = false);
    }

    final text = _inputController.text.trim();
    final imagePath = _pendingImagePath;

    if ((text.isEmpty && imagePath == null) || !_isModelReady || _isGenerating) {
      return;
    }

    final prompt = text.isEmpty ? 'Describe this image in detail.' : text;

    final userMessage = ChatMessage(
      id: 'u-${DateTime.now().microsecondsSinceEpoch}',
      role: MessageRole.user,
      text: text.isEmpty ? '📷 Image' : text,
      imagePath: imagePath,
    );

    setState(() {
      _messages.add(userMessage);
      _isGenerating = true;
      _pendingImagePath = null;
    });
    _inputController.clear();
    _scrollToBottom();

    try {
      final reply = await widget.gemmaService.generate(
        prompt,
        imagePath: imagePath,
      );
      if (!mounted) {
        return;
      }

      setState(() {
        _messages.add(
          ChatMessage(
            id: 'a-${DateTime.now().microsecondsSinceEpoch}',
            role: MessageRole.assistant,
            text: reply,
          ),
        );
        _isGenerating = false;
      });
      _scrollToBottom();
    } catch (error) {
      if (!mounted) {
        return;
      }
      setState(() => _isGenerating = false);
      _showErrorDialog(
        title: 'Generation failed',
        message: error.toString(),
      );
    }
  }

  Future<void> _pickImage() async {
    if (!_isModelReady || _isGenerating) {
      return;
    }

    final source = await showModalBottomSheet<ImageSource>(
      context: context,
      builder: (context) {
        return SafeArea(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              ListTile(
                leading: const Icon(Icons.photo_library_outlined),
                title: const Text('Gallery'),
                onTap: () => Navigator.pop(context, ImageSource.gallery),
              ),
              ListTile(
                leading: const Icon(Icons.photo_camera_outlined),
                title: const Text('Camera'),
                onTap: () => Navigator.pop(context, ImageSource.camera),
              ),
            ],
          ),
        );
      },
    );

    if (source == null || !mounted) {
      return;
    }

    if (source == ImageSource.camera) {
      final cameraStatus = await Permission.camera.request();
      if (!cameraStatus.isGranted) {
        _showSnackBar('Camera permission is required');
        return;
      }
    }

    try {
      final picked = await _imagePicker.pickImage(
        source: source,
        maxWidth: 1280,
        maxHeight: 1280,
        imageQuality: 85,
      );
      if (picked == null || !mounted) {
        return;
      }

      final savedPath = await _persistPickedImage(picked);
      setState(() => _pendingImagePath = savedPath);
    } catch (error) {
      _showErrorDialog(
        title: 'Image pick failed',
        message: error.toString(),
      );
    }
  }

  Future<String> _persistPickedImage(XFile picked) async {
    final supportDir = await getApplicationSupportDirectory();
    final imagesDir = Directory(p.join(supportDir.path, 'chat_images'));
    if (!await imagesDir.exists()) {
      await imagesDir.create(recursive: true);
    }

    final extension = p.extension(picked.path).isEmpty
        ? '.jpg'
        : p.extension(picked.path);
    final target = File(
      p.join(
        imagesDir.path,
        'img_${DateTime.now().microsecondsSinceEpoch}$extension',
      ),
    );
    await File(picked.path).copy(target.path);
    return target.path;
  }

  Future<void> _toggleListening() async {
    if (_isGenerating || !_isModelReady) {
      return;
    }

    if (_isListening) {
      await _speech.stop();
      setState(() => _isListening = false);
      return;
    }

    final micStatus = await Permission.microphone.request();
    if (!micStatus.isGranted) {
      _showSnackBar('Microphone permission is required for voice input');
      return;
    }

    if (!_speechReady) {
      await _initSpeech();
    }
    if (!_speechReady) {
      _showSnackBar('Speech recognition is not available on this device');
      return;
    }

    setState(() => _isListening = true);

    await _speech.listen(
      onResult: (result) {
        if (!mounted) {
          return;
        }
        _inputController.value = TextEditingValue(
          text: result.recognizedWords,
          selection: TextSelection.collapsed(
            offset: result.recognizedWords.length,
          ),
        );
        if (result.finalResult) {
          setState(() => _isListening = false);
        }
      },
      listenOptions: SpeechListenOptions(
        listenMode: ListenMode.confirmation,
        partialResults: true,
        cancelOnError: true,
      ),
    );
  }

  Future<void> _regenerateLast() async {
    if (_isGenerating || !_isModelReady || _messages.isEmpty) {
      return;
    }

    final lastAssistantIndex = _messages.lastIndexWhere(
      (message) => message.isAssistant,
    );
    if (lastAssistantIndex < 0) {
      return;
    }

    final historyForReplay = _messages.sublist(0, lastAssistantIndex);
    final userTurns = historyForReplay
        .where((message) => message.isUser)
        .toList(growable: false);

    if (userTurns.isEmpty) {
      return;
    }

    setState(() {
      _messages.removeRange(lastAssistantIndex, _messages.length);
      _isGenerating = true;
    });
    _scrollToBottom();

    try {
      await widget.gemmaService.resetChat();

      for (var i = 0; i < userTurns.length - 1; i++) {
        final turn = userTurns[i];
        final prompt = turn.text == '📷 Image'
            ? 'Describe this image in detail.'
            : turn.text;
        await widget.gemmaService.generate(
          prompt,
          imagePath: turn.imagePath,
        );
      }

      final last = userTurns.last;
      final lastPrompt = last.text == '📷 Image'
          ? 'Describe this image in detail.'
          : last.text;
      final reply = await widget.gemmaService.generate(
        lastPrompt,
        imagePath: last.imagePath,
      );

      if (!mounted) {
        return;
      }

      setState(() {
        _messages.add(
          ChatMessage(
            id: 'a-${DateTime.now().microsecondsSinceEpoch}',
            role: MessageRole.assistant,
            text: reply,
          ),
        );
        _isGenerating = false;
      });
      _scrollToBottom();
    } catch (error) {
      if (!mounted) {
        return;
      }
      setState(() => _isGenerating = false);
      _showErrorDialog(
        title: 'Regenerate failed',
        message: error.toString(),
      );
    }
  }

  Future<void> _clearChat() async {
    if (_isGenerating) {
      return;
    }

    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) {
        return AlertDialog(
          title: const Text('Clear chat?'),
          content: const Text(
            'This removes the conversation from the screen and resets the on-device session.',
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(context).pop(false),
              child: const Text('Cancel'),
            ),
            FilledButton(
              onPressed: () => Navigator.of(context).pop(true),
              child: const Text('Clear'),
            ),
          ],
        );
      },
    );

    if (confirmed != true || !mounted) {
      return;
    }

    try {
      if (_isModelReady) {
        await widget.gemmaService.resetChat();
      }
      setState(() {
        _messages.clear();
        _pendingImagePath = null;
      });
      _showSnackBar('Chat cleared');
    } catch (error) {
      _showErrorDialog(
        title: 'Clear failed',
        message: error.toString(),
      );
    }
  }

  void _scrollToBottom() {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!_scrollController.hasClients) {
        return;
      }
      _scrollController.animateTo(
        _scrollController.position.maxScrollExtent + 80,
        duration: const Duration(milliseconds: 280),
        curve: Curves.easeOut,
      );
    });
  }

  void _showSnackBar(String message) {
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text(message)),
    );
  }

  Future<void> _showErrorDialog({
    required String title,
    required String message,
  }) async {
    if (!mounted) {
      return;
    }

    await showDialog<void>(
      context: context,
      builder: (context) {
        return AlertDialog(
          title: Text(title),
          content: SingleChildScrollView(child: Text(message)),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(context).pop(),
              child: const Text('OK'),
            ),
            if (_initError != null)
              FilledButton(
                onPressed: () {
                  Navigator.of(context).pop();
                  _bootstrap();
                },
                child: const Text('Retry'),
              ),
          ],
        );
      },
    );
  }

  @override
  Widget build(BuildContext context) {
    final colorScheme = Theme.of(context).colorScheme;

    return Scaffold(
      appBar: AppBar(
        title: const Text('LocalGPT'),
        centerTitle: false,
        actions: [
          IconButton(
            tooltip: 'Clear chat',
            onPressed: _messages.isEmpty || _isGenerating ? null : _clearChat,
            icon: const Icon(Icons.delete_outline_rounded),
          ),
        ],
      ),
      body: Column(
        children: [
          if (_isInitializing) _buildLoadingBanner(colorScheme),
          if (!_isInitializing && _initError != null)
            _buildErrorBanner(colorScheme),
          Expanded(child: _buildMessageList(colorScheme)),
          ChatInputBar(
            controller: _inputController,
            enabled: _isModelReady && _initError == null,
            isBusy: _isGenerating,
            isListening: _isListening,
            attachedImagePath: _pendingImagePath,
            onClearImage: () => setState(() => _pendingImagePath = null),
            onPickImage: _pickImage,
            onToggleListening: _toggleListening,
            onSend: _sendMessage,
          ),
        ],
      ),
    );
  }

  Widget _buildLoadingBanner(ColorScheme colorScheme) {
    final percent = (_copyProgress * 100).clamp(0, 100).toStringAsFixed(0);

    return Material(
      color: colorScheme.surfaceContainerHighest,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 12, 16, 12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              _copyProgress > 0 && _copyProgress < 1
                  ? 'Preparing Gemma model… $percent%'
                  : 'Loading Gemma 3n on device…',
              style: Theme.of(context).textTheme.bodyMedium,
            ),
            const SizedBox(height: 10),
            LinearProgressIndicator(
              value: _copyProgress > 0 && _copyProgress < 1
                  ? _copyProgress
                  : null,
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildErrorBanner(ColorScheme colorScheme) {
    return Material(
      color: colorScheme.errorContainer,
      child: ListTile(
        leading: Icon(Icons.error_outline, color: colorScheme.onErrorContainer),
        title: Text(
          'Model not ready',
          style: TextStyle(color: colorScheme.onErrorContainer),
        ),
        subtitle: Text(
          _initError ?? 'Unknown error',
          maxLines: 2,
          overflow: TextOverflow.ellipsis,
          style: TextStyle(color: colorScheme.onErrorContainer),
        ),
        trailing: TextButton(
          onPressed: _bootstrap,
          child: const Text('Retry'),
        ),
      ),
    );
  }

  Widget _buildMessageList(ColorScheme colorScheme) {
    if (_messages.isEmpty && !_isGenerating) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(
                Icons.chat_bubble_outline_rounded,
                size: 56,
                color: colorScheme.primary,
              ),
              const SizedBox(height: 16),
              Text(
                'Chat with Gemma 3n offline',
                style: Theme.of(context).textTheme.titleLarge,
                textAlign: TextAlign.center,
              ),
              const SizedBox(height: 8),
              Text(
                'Type, speak, or attach an image. Everything stays on this device.',
                style: Theme.of(context).textTheme.bodyMedium?.copyWith(
                      color: colorScheme.onSurfaceVariant,
                    ),
                textAlign: TextAlign.center,
              ),
            ],
          ),
        ),
      );
    }

    final itemCount = _messages.length + (_isGenerating ? 1 : 0);

    return ListView.builder(
      controller: _scrollController,
      padding: const EdgeInsets.only(top: 8, bottom: 16),
      itemCount: itemCount,
      itemBuilder: (context, index) {
        if (_isGenerating && index == itemCount - 1) {
          return const TypingIndicator();
        }

        final message = _messages[index];
        final isLastAssistant = message.isAssistant &&
            index == _messages.lastIndexWhere((item) => item.isAssistant);

        return TweenAnimationBuilder<double>(
          tween: Tween<double>(begin: 0, end: 1),
          duration: const Duration(milliseconds: 220),
          curve: Curves.easeOut,
          builder: (context, value, child) {
            return Opacity(
              opacity: value,
              child: Transform.translate(
                offset: Offset(0, 12 * (1 - value)),
                child: child,
              ),
            );
          },
          child: MessageBubble(
            message: message,
            showRegenerate: isLastAssistant && !_isGenerating,
            onCopy: () => _showSnackBar('Copied to clipboard'),
            onRegenerate: _regenerateLast,
          ),
        );
      },
    );
  }
}
