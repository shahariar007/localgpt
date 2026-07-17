enum MessageRole { user, assistant }

class ChatMessage {
  ChatMessage({
    required this.id,
    required this.role,
    required this.text,
    DateTime? createdAt,
  }) : createdAt = createdAt ?? DateTime.now();

  final String id;
  final MessageRole role;
  final String text;
  final DateTime createdAt;

  bool get isUser => role == MessageRole.user;

  bool get isAssistant => role == MessageRole.assistant;

  ChatMessage copyWith({
    String? id,
    MessageRole? role,
    String? text,
    DateTime? createdAt,
  }) {
    return ChatMessage(
      id: id ?? this.id,
      role: role ?? this.role,
      text: text ?? this.text,
      createdAt: createdAt ?? this.createdAt,
    );
  }
}
