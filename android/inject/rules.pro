# The other app may have the same libraries, of another version: what is ours gets names of its own.
-repackageclasses com.btbridge.inject.x
# Java and Android look for these by their names.
-keep public class com.btbridge.inject.Trust$* { public *; }
