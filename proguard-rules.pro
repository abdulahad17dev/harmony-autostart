# harmony-autostart / noticecenter · R8 rules
# The single manifest-referenced class is instantiated BY NAME by the framework
# (ContentProvider), so it must be kept with its original name and all members.

-keep public class com.avatr.ivi.noticecenter.NoticecenterProvider { *; }

# Clean output: no notes/warnings for the (single, fully-covered) class.
-dontnote android.**
-dontwarn android.**