package com.aiscreentranslator.ui.theme

import androidx.compose.ui.graphics.Color

// Liquid Glass palette extracted directly from liquid_glass.html
val LiquidDarkBase = Color(0xFF0C0E1C)       // vec3(.047, .055, .11)
val LiquidDarkDeep = Color(0xFF0C1030)       // --bg: #0c1030
val LiquidLightBase = Color(0xFFF7F9FF)      // --bg: #fff with subtle cool air
val LiquidLightInk = Color(0xFF0B1B33)       // --ink: #0b1b33

// Aurora app background — dark "night sky" and light "pastel dawn" gradient stops
val AuroraNightTop = Color(0xFF0B1030)
val AuroraNightMid = Color(0xFF1A0F45)
val AuroraNightBottom = Color(0xFF06222F)
val AuroraDayTop = Color(0xFFF4F6FF)
val AuroraDayMid = Color(0xFFF0EBFF)
val AuroraDayBottom = Color(0xFFE4F5FF)

// 7 Animated Rainbow Glow Orbs from liquid_glass.html shader
val OrbCoral = Color(0xFFFF5C6B)             // vec3(1., .36, .42)
val OrbOrange = Color(0xFFFF9940)            // vec3(1., .6, .25)
val OrbGold = Color(0xFFFFD640)              // vec3(1., .84, .25)
val OrbMint = Color(0xFF4DD985)              // vec3(.3, .85, .52)
val OrbSky = Color(0xFF38C2FF)               // vec3(.22, .76, 1.)
val OrbIndigo = Color(0xFF5E73FF)            // vec3(.37, .45, 1.)
val OrbViolet = Color(0xFFB866FF)            // vec3(.72, .4, 1.)

// Interactive accents from liquid_glass.html
val LiquidBlue = Color(0xFF0A84FF)           // slider fill #0a84ff
val LiquidGreen = Color(0xFF34C759)          // switch active #34c759
val ElectricBlue = Color(0xFF2F80FF)
val CyanGlow = Color(0xFF38BDF8)
val LiveViolet = Color(0xFF8B5CF6)
val GamingIndigo = Color(0xFF6366F1)

// Semantic status colors
val StatusSuccess = Color(0xFF34C759)
val StatusWarning = Color(0xFFFFA726)
val StatusError = Color(0xFFFF4D5A)

// Legacy aliases kept for smooth cross-screen usage
val DeepBlack = LiquidDarkBase
val DarkGraphite = Color(0xFF141822)
val SurfaceElevated = Color(0xFF1C2338)
val TextPrimary = Color(0xFFF8FAFC)
val TextSecondary = Color(0xFF94A3B8)
val GlassBorder = Color(0x55FFFFFF)
