# AutoStart (com.redautostart) · R8 rules
# Entry points (MainActivity, AutostartService) are already kept automatically
# because they are referenced in AndroidManifest.xml. These rules are defensive
# and document the public surface.

# App data class + preferences holder used across the UI.
-keep class com.redautostart.App { *; }
-keep class com.redautostart.Prefs { *; }

# Custom view inflated from layout XML (kept by aapt2, explicit here for clarity).
-keep class com.redautostart.AppBoard { *; }

# No reflection / serialization libraries are used; nothing else needs keeping.