# The other app may have the same libraries, of another version: what is ours gets names of its own.
-repackageclasses com.btbridge.inject.x
# Java and Android look for these by their names.
-keep public class com.btbridge.inject.Trust$* { public *; }
# Never made in the usual way, so it looks as if nobody needs it.
-keep class android.net.BtBridgeConnectivity { *; }
-keep class com.btbridge.inject.Online { public *; }
