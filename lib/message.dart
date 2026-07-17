enum MessageRole { user, assistant }

class ChatMessage {
  ChatMessage({
    required this.id,
    required this.role,
    required this.text,
    this.imagePath,
    DateTime? createdAt,
  }) : createdAt = createdAt ?? DateTime.now();

  final String id;
  final MessageRole role;
  final String text;
  final String? imagePath;
  final DateTime createdAt;

  bool get isUser => role == MessageRole.user;

  bool get isAssistant => role == MessageRole.assistant;

  bool get hasImage => imagePath != null && imagePath!.isNotEmpty;

  ChatMessage copyWith({
    String? id,
    MessageRole? role,
    String? text,
    String? imagePath,
    DateTime? createdAt,
  }) {
    return ChatMessage(
      id: id ?? this.id,
      role: role ?? this.role,
      text: text ?? this.text,
      imagePath: imagePath ?? this.imagePath,
      createdAt: createdAt ?? this.createdAt,
    );
  }
}
