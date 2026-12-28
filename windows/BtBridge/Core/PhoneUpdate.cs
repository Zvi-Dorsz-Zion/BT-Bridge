namespace BtBridge.Core;

/// <summary>
/// The phone app of the same version travels inside this program (built in by בנייה.cmd), so a phone with an older
/// version can be updated from here without internet.
/// </summary>
public static class PhoneUpdate
{
    private const string Resource = "phone.apk";

    public static bool Available => typeof(PhoneUpdate).Assembly.GetManifestResourceInfo(Resource) != null;

    private static readonly object Lock = new();
    private static string? _ready;

    /// <summary>The same file every time, as long as it is there: a phone that asks again goes on with what it has.</summary>
    public static FileInfo Ready()
    {
        lock (Lock)
        {
            if (_ready == null || !File.Exists(_ready)) _ready = Extract();
            return new FileInfo(_ready);
        }
    }

    /// <summary>Writes the app to a temporary file and returns its path.</summary>
    public static string Extract()
    {
        using var src = typeof(PhoneUpdate).Assembly.GetManifestResourceStream(Resource)
            ?? throw new IOException("האפליקציה לטלפון לא נמצאת בתוכנה הזו");
        var file = Path.Combine(TempFiles.NewDir("עדכון"), $"גשר בלוטוס {AppInfo.Version}.apk");
        using var dst = File.Create(file);
        src.CopyTo(dst);
        return file;
    }
}
