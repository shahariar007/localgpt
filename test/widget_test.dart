import 'package:flutter_test/flutter_test.dart';

import 'package:localgpt/gemma_service.dart';
import 'package:localgpt/main.dart';

void main() {
  testWidgets('LocalGPT setup screen builds', (WidgetTester tester) async {
    await tester.pumpWidget(LocalGptApp(gemmaService: GemmaService()));
    await tester.pump();

    expect(find.text('LocalGPT'), findsWidgets);
  });
}
