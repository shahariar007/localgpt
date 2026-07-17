import 'dart:io';

import 'package:flutter/material.dart';

class ChatInputBar extends StatelessWidget {
  const ChatInputBar({
    super.key,
    required this.controller,
    required this.onSend,
    required this.onPickImage,
    required this.onToggleListening,
    this.attachedImagePath,
    this.onClearImage,
    this.enabled = true,
    this.isBusy = false,
    this.isListening = false,
  });

  final TextEditingController controller;
  final VoidCallback onSend;
  final VoidCallback onPickImage;
  final VoidCallback onToggleListening;
  final String? attachedImagePath;
  final VoidCallback? onClearImage;
  final bool enabled;
  final bool isBusy;
  final bool isListening;

  @override
  Widget build(BuildContext context) {
    final colorScheme = Theme.of(context).colorScheme;
    final canInteract = enabled && !isBusy;

    return SafeArea(
      top: false,
      child: Material(
        elevation: 3,
        color: colorScheme.surface,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(8, 10, 8, 12),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              if (attachedImagePath != null) ...[
                Align(
                  alignment: Alignment.centerLeft,
                  child: Padding(
                    padding: const EdgeInsets.fromLTRB(8, 0, 8, 8),
                    child: Stack(
                      clipBehavior: Clip.none,
                      children: [
                        ClipRRect(
                          borderRadius: BorderRadius.circular(12),
                          child: Image.file(
                            File(attachedImagePath!),
                            width: 88,
                            height: 88,
                            fit: BoxFit.cover,
                          ),
                        ),
                        Positioned(
                          top: -8,
                          right: -8,
                          child: IconButton.filledTonal(
                            onPressed: canInteract ? onClearImage : null,
                            icon: const Icon(Icons.close, size: 16),
                            style: IconButton.styleFrom(
                              padding: const EdgeInsets.all(4),
                              minimumSize: const Size(28, 28),
                              tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ],
              Row(
                crossAxisAlignment: CrossAxisAlignment.end,
                children: [
                  IconButton(
                    tooltip: 'Attach image',
                    onPressed: canInteract ? onPickImage : null,
                    icon: const Icon(Icons.image_outlined),
                  ),
                  IconButton(
                    tooltip: isListening ? 'Stop listening' : 'Voice to text',
                    onPressed: canInteract ? onToggleListening : null,
                    icon: Icon(
                      isListening ? Icons.mic : Icons.mic_none_rounded,
                      color: isListening ? colorScheme.error : null,
                    ),
                  ),
                  Expanded(
                    child: TextField(
                      controller: controller,
                      enabled: canInteract,
                      minLines: 1,
                      maxLines: 5,
                      textInputAction: TextInputAction.send,
                      onSubmitted: (_) {
                        if (canInteract) {
                          onSend();
                        }
                      },
                      decoration: InputDecoration(
                        hintText: isBusy
                            ? 'Gemma is thinking…'
                            : isListening
                                ? 'Listening…'
                                : 'Message LocalGPT',
                        filled: true,
                        fillColor: colorScheme.surfaceContainerHighest,
                        contentPadding: const EdgeInsets.symmetric(
                          horizontal: 16,
                          vertical: 12,
                        ),
                        border: OutlineInputBorder(
                          borderRadius: BorderRadius.circular(24),
                          borderSide: BorderSide.none,
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(width: 4),
                  FilledButton(
                    onPressed: canInteract ? onSend : null,
                    style: FilledButton.styleFrom(
                      shape: const CircleBorder(),
                      padding: const EdgeInsets.all(14),
                    ),
                    child: isBusy
                        ? SizedBox(
                            width: 20,
                            height: 20,
                            child: CircularProgressIndicator(
                              strokeWidth: 2.2,
                              color: colorScheme.onPrimary,
                            ),
                          )
                        : const Icon(Icons.send_rounded),
                  ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}
