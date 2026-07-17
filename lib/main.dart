import 'package:flutter/material.dart';

import 'gemma_service.dart';
import 'model_setup_page.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(LocalGptApp(gemmaService: GemmaService()));
}

class LocalGptApp extends StatelessWidget {
  const LocalGptApp({super.key, required this.gemmaService});

  final GemmaService gemmaService;

  @override
  Widget build(BuildContext context) {
    final lightScheme = ColorScheme.fromSeed(
      seedColor: const Color(0xFF0B57D0),
      brightness: Brightness.light,
    );
    final darkScheme = ColorScheme.fromSeed(
      seedColor: const Color(0xFFA8C7FA),
      brightness: Brightness.dark,
    );

    return MaterialApp(
      title: 'LocalGPT',
      debugShowCheckedModeBanner: false,
      themeMode: ThemeMode.system,
      theme: ThemeData(
        useMaterial3: true,
        colorScheme: lightScheme,
        appBarTheme: AppBarTheme(
          backgroundColor: lightScheme.surface,
          foregroundColor: lightScheme.onSurface,
          elevation: 0,
          scrolledUnderElevation: 1,
        ),
      ),
      darkTheme: ThemeData(
        useMaterial3: true,
        colorScheme: darkScheme,
        appBarTheme: AppBarTheme(
          backgroundColor: darkScheme.surface,
          foregroundColor: darkScheme.onSurface,
          elevation: 0,
          scrolledUnderElevation: 1,
        ),
      ),
      home: ModelSetupPage(gemmaService: gemmaService),
    );
  }
}
