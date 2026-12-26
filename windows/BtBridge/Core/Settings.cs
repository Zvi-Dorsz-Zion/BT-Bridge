using System.Security.Cryptography;
using System.Text.Json;

namespace BtBridge.Core;

public static class Log
{
    private static readonly object Gate = new();

    /// <summary>Settings, identity and log folder. Tests point it elsewhere.</summary>
    public static string Dir { get; set; } =
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "BtBridge");

    public static void Write(string msg)
    {
        try
        {
            lock (Gate)
            {
                Directory.CreateDirectory(Dir);
                var f = Path.Combine(Dir, "log.txt");
                if (File.Exists(f) && new FileInfo(f).Length > 2_000_000) File.Move(f, f + ".old", true);
                File.AppendAllText(f, $"{DateTime.Now:yyyy-MM-dd HH:mm:ss.fff} {msg}{Environment.NewLine}");
            }
        }
        catch { }
    }

    /// <summary>The end of the log, for the other device's "show log" (PROTOCOL.md section 4, "log").</summary>
    public static string Tail(int maxBytes)
    {
        try
        {
            lock (Gate)
            {
                var f = Path.Combine(Dir, "log.txt");
                if (!File.Exists(f)) return "";
                using var fs = new FileStream(f, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
                fs.Seek(Math.Max(0, fs.Length - maxBytes), SeekOrigin.Begin);
                return new StreamReader(fs, System.Text.Encoding.UTF8).ReadToEnd();
            }
        }
        catch (Exception ex) { return "היומן לא נקרא: " + ex.Message; }
    }
}

/// <summary>Turns any error into a Hebrew message for the user; the original goes to the log.</summary>
public static class Heb
{
    public static bool IsHebrew(string? s) => s != null && s.Any(c => c >= '\u0590' && c <= '\u05FF');

    public static string Of(Exception ex)
    {
        if (ex is AggregateException { InnerException: { } inner }) ex = inner;
        if (IsHebrew(ex.Message)) return ex.Message;
        Log.Write("error (shown in Hebrew): " + ex);
        return ex switch
        {
            OperationCanceledException => "בוטל",
            TimeoutException => "אין תשובה מהמכשיר השני",
            System.Net.Sockets.SocketException => "החיבור נכשל. ודא שגשר בלוטוס פתוח במכשיר השני ושהבלוטוס דלוק.",
            UnauthorizedAccessException => "אין הרשאה לקובץ או לתיקייה הזו",
            FileNotFoundException or DirectoryNotFoundException => "הקובץ או התיקייה לא נמצאו",
            PathTooLongException => "הנתיב ארוך מדי",
            EndOfStreamException => "החיבור נסגר",
            IOException io when (io.HResult & 0xFFFF) is 32 or 33 => "הקובץ פתוח בתוכנה אחרת",
            IOException io when (io.HResult & 0xFFFF) is 39 or 112 => "אין מספיק מקום בדיסק",
            IOException => "בעיה בחיבור או בקובץ",
            _ => "שגיאה לא צפויה (הפרטים נשמרו ביומן)",
        };
    }
}

public sealed class TrustedDevice
{
    public string Fp { get; set; } = "";
    public string Pub { get; set; } = "";
    public string Name { get; set; } = "";
    public string Address { get; set; } = "";
    public string Os { get; set; } = "";
    /// <summary>Where it was last reached over Wi-Fi without Bluetooth ("192.168.1.7:28415"), or empty if it never was.</summary>
    public string Wifi { get; set; } = "";
}

/// <summary>A folder or file on another device that the user saved for quick access.</summary>
public sealed class SavedPlace
{
    public string Name { get; set; } = "";
    public string Path { get; set; } = "";
    public bool IsDir { get; set; } = true;
}

/// <summary>%APPDATA%\BtBridge\settings.json. Secrets (password key) are DPAPI-protected.</summary>
public sealed class AppSettings
{
    public string DeviceName { get; set; } = "המחשב שלי";
    public string DownloadDir { get; set; } = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "גשר בלוטוס");
    public bool CloseToTray { get; set; } = true;
    /// <summary>The colors of the windows: "light", "dark", or "auto" (as Windows is set for apps).</summary>
    public string Theme { get; set; } = "auto";
    /// <summary>Files opened only for viewing (and clipboard copies) are deleted after this many hours.</summary>
    public int ViewCleanupHours { get; set; } = 1;
    /// <summary>Reconnects by itself to known devices that are in range.</summary>
    public bool AutoReconnect { get; set; } = true;
    /// <summary>"Wi-Fi only": Bluetooth is not used at all, neither for listening nor for connecting (PROTOCOL.md section 9).</summary>
    public bool WifiOnly { get; set; }
    /// <summary>Lets known devices view and control this computer's screen.</summary>
    public bool AllowControl { get; set; } = true;
    /// <summary>"auto": join the phone's temporary hotspot when there is no shared network. "off": never.</summary>
    public string DirectMode { get; set; } = "auto";
    /// <summary>Text copied on one device can be pasted on the other.</summary>
    public bool ShareClipboard { get; set; } = true;
    /// <summary>Notifications that appear on the phone show up next to the clock here too.</summary>
    public bool ShowPhoneNotifications { get; set; } = true;
    /// <summary>The kinds of messages next to the clock that the user turned off (names of <see cref="NoticeKind"/>).</summary>
    public List<string> HiddenNotices { get; set; } = new();

    public bool Shows(NoticeKind kind)
    {
        lock (Gate) return kind == NoticeKind.Always || !HiddenNotices.Contains(kind.ToString());
    }

    /// <summary>Doesn't save: the settings window saves everything together.</summary>
    public void SetShows(NoticeKind kind, bool on)
    {
        lock (Gate)
        {
            HiddenNotices.Remove(kind.ToString());
            if (!on) HiddenNotices.Add(kind.ToString());
        }
    }

    /// <summary>"Send to → גשר בלוטוס" in File Explorer's right-click menu.</summary>
    public bool SendToMenu { get; set; } = true;
    /// <summary>Which browser the other device controls as "a separate browser": "edge" or "chrome" (the other one if it is missing). Google's account sync exists only in Chrome.</summary>
    public string Browser { get; set; } = "edge";
    /// <summary>The page the separate browser opens with.</summary>
    public string BrowserHome { get; set; } = "https://www.google.com";
    /// <summary>Sites the separate browser asks for as a phone ("example.com"), chosen from the phone's menu.</summary>
    public List<string> MobileSites { get; set; } = new();

    public bool IsMobileSite(string site)
    {
        lock (Gate) return MobileSites.Contains(site);
    }

    public void SetMobileSite(string site, bool on)
    {
        lock (Gate)
        {
            if (MobileSites.Contains(site) == on) return;
            if (on) MobileSites.Add(site);
            else MobileSites.Remove(site);
        }
        Save();
    }

    /// <summary>The copy of each phone's list of sites with a way of their own (<see cref="Core.SiteWays"/>), by its fingerprint.</summary>
    public Dictionary<string, List<SiteWay>> SiteWays { get; set; } = new();

    public List<SiteWay> SiteWaysFor(string fp)
    {
        lock (Gate) return SiteWays.TryGetValue(fp, out var l) ? l.ToList() : new List<SiteWay>();
    }

    public void MergeSiteWays(string fp, System.Text.Json.Nodes.JsonArray items)
    {
        lock (Gate)
        {
            if (!SiteWays.TryGetValue(fp, out var l)) l = new List<SiteWay>();
            if (!Core.SiteWays.Merge(l, items)) return;
            SiteWays[fp] = l;
        }
        SaveQuietly();
    }

    /// <summary>The shared list of sites (<see cref="SharedSites"/>): "auto" looks for a newer one every day, "manual" only when asked, "off": phones don't get any.</summary>
    public string SiteListMode { get; set; } = "auto";
    public DateTime SiteListChecked { get; set; }
    /// <summary>What users of phones agreed to offer for that list, until it is sent: the site and its way.</summary>
    public Dictionary<string, string> SiteOffers { get; set; } = new();
    public DateTime SiteOffersSent { get; set; }

    /// <summary>Null takes it back. Doesn't save.</summary>
    public bool SetSiteOffer(string site, string? way, int most)
    {
        lock (Gate)
        {
            if (way == null) return SiteOffers.Remove(site);
            if (SiteOffers.TryGetValue(site, out var now) ? now == way : SiteOffers.Count >= most) return false;
            SiteOffers[site] = way;
            return true;
        }
    }

    public Dictionary<string, string> SiteOffersNow()
    {
        lock (Gate) return new Dictionary<string, string>(SiteOffers);
    }

    /// <summary>These were sent. One that was changed meanwhile stays for the next time.</summary>
    public void SiteOffersDone(Dictionary<string, string> sent)
    {
        lock (Gate)
        {
            foreach (var (site, way) in sent) if (SiteOffers.TryGetValue(site, out var now) && now == way) SiteOffers.Remove(site);
            SiteOffersSent = DateTime.UtcNow;
        }
        SaveQuietly();
    }

    /// <summary>About newer versions (<see cref="News"/>): when it was last looked for, what the user was told, and what they answered.</summary>
    public DateTime NewsChecked { get; set; }
    public string NewsTold { get; set; } = "";
    public DateTime NewsRemindAt { get; set; }
    public string NewsSkipped { get; set; } = "";
    /// <summary>The user saw what is new up to this version, here or on a phone. Empty: not since this is kept.</summary>
    public string NewsSeen { get; set; } = "";

    /// <summary>The Google accounts of "גשר צ'אט", by their number in the separate browser (u/0, u/1...).</summary>
    public List<int> ChatAccounts { get; set; } = new() { 0 };

    public List<int> ChatAccountList()
    {
        lock (Gate) return ChatAccounts.Count == 0 ? new List<int> { 0 } : ChatAccounts.Distinct().Order().ToList();
    }

    /// <summary>One more, with the next number. Google gives it to the next account that signs in there.</summary>
    public int AddChatAccount()
    {
        int n;
        lock (Gate)
        {
            n = ChatAccounts.Count == 0 ? 1 : ChatAccounts.Max() + 1;
            if (ChatAccounts.Count == 0) ChatAccounts.Add(0);
            ChatAccounts.Add(n);
        }
        Save();
        return n;
    }

    public void RemoveChatAccount(int n)
    {
        lock (Gate)
        {
            ChatAccounts.Remove(n);
            if (ChatAccounts.Count == 0) ChatAccounts.Add(0);
        }
        Save();
    }

    /// <summary>The same, for "גשר מייל".</summary>
    public List<int> MailAccounts { get; set; } = new() { 0 };

    public List<int> MailAccountList()
    {
        lock (Gate) return MailAccounts.Count == 0 ? new List<int> { 0 } : MailAccounts.Distinct().Order().ToList();
    }

    public int AddMailAccount()
    {
        int n;
        lock (Gate)
        {
            n = MailAccounts.Count == 0 ? 1 : MailAccounts.Max() + 1;
            if (MailAccounts.Count == 0) MailAccounts.Add(0);
            MailAccounts.Add(n);
        }
        Save();
        return n;
    }

    public void RemoveMailAccount(int n)
    {
        lock (Gate)
        {
            MailAccounts.Remove(n);
            if (MailAccounts.Count == 0) MailAccounts.Add(0);
        }
        Save();
    }

    /// <summary>Local nicknames by fingerprint (or by Bluetooth address for devices never connected).</summary>
    public Dictionary<string, string> Nicknames { get; set; } = new();

    /// <summary>Sort chosen per folder ("name|asc", "date|desc", ...), keyed by device fingerprint + path.</summary>
    public Dictionary<string, string> Sorts { get; set; } = new();

    public string NameFor(string key, string fallback)
    {
        lock (Gate) return Nicknames.TryGetValue(key, out var n) && n.Length > 0 ? n : fallback;
    }

    public void SetNickname(string key, string? name)
    {
        lock (Gate)
        {
            if (string.IsNullOrWhiteSpace(name)) Nicknames.Remove(key);
            else Nicknames[key] = name.Trim();
        }
        Save();
    }

    /// <summary>Saved places ("שמורים") on each device, keyed by its fingerprint, in the order they were added.</summary>
    public Dictionary<string, List<SavedPlace>> Saved { get; set; } = new();

    public List<SavedPlace> SavedFor(string fp)
    {
        lock (Gate) return Saved.TryGetValue(fp, out var l) ? l.ToList() : new List<SavedPlace>();
    }

    public bool IsSaved(string fp, string path)
    {
        lock (Gate) return Saved.TryGetValue(fp, out var l) && l.Any(x => x.Path == path);
    }

    public void AddSaved(string fp, SavedPlace p)
    {
        lock (Gate)
        {
            if (!Saved.TryGetValue(fp, out var l)) Saved[fp] = l = new List<SavedPlace>();
            if (l.Any(x => x.Path == p.Path)) return;
            l.Add(p);
        }
        Save();
    }

    public void RemoveSaved(string fp, string path)
    {
        lock (Gate)
        {
            if (Saved.TryGetValue(fp, out var l)) l.RemoveAll(x => x.Path == path);
        }
        Save();
    }

    public string PwSalt { get; set; } = "";
    public int PwIter { get; set; } = 50_000;
    public string PwKeyProtected { get; set; } = "";
    public List<TrustedDevice> Trusted { get; set; } = new();

    private static string FilePath => Path.Combine(Log.Dir, "settings.json");
    private static readonly object Gate = new();

    public static AppSettings Load()
    {
        // The settings, or else the copy kept from the save before (a damaged file must not wipe the password and
        // every known device without a word).
        foreach (var f in new[] { FilePath, FilePath + ".bak" })
        {
            try
            {
                if (!File.Exists(f)) continue;
                var s = JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(f)) ?? throw new IOException("empty");
                // Older versions used the computer's technical (English) name.
                if (s.DeviceName == Environment.MachineName) s.DeviceName = "המחשב שלי";
                if (f != FilePath) Log.Write("settings: loaded the backup copy");
                return s;
            }
            catch (Exception ex)
            {
                Log.Write($"settings load ({Path.GetFileName(f)}): " + ex.Message);
                try { File.Copy(f, f + $".bad-{DateTime.Now:yyyyMMdd-HHmmss}", true); } catch { }
            }
        }
        return new AppSettings();
    }

    public void Save()
    {
        lock (Gate)
        {
            Directory.CreateDirectory(Log.Dir);
            var tmp = FilePath + ".tmp";
            var bytes = JsonSerializer.SerializeToUtf8Bytes(this, new JsonSerializerOptions { WriteIndented = true });
            // Written all the way to the disk before it replaces the old file, so a power cut can't leave it half written.
            using (var fs = new FileStream(tmp, FileMode.Create, FileAccess.Write, FileShare.None))
            {
                fs.Write(bytes);
                fs.Flush(true);
            }
            try
            {
                if (File.Exists(FilePath)) File.Replace(tmp, FilePath, FilePath + ".bak", ignoreMetadataErrors: true);
                else File.Move(tmp, FilePath);
            }
            catch (IOException) { File.Move(tmp, FilePath, true); } // e.g. another program holds the old file: as before
        }
    }

    /// <summary>Save for background threads (connecting): a failed write is logged and must not fail the connection.</summary>
    internal void SaveQuietly()
    {
        try { Save(); }
        catch (Exception ex) { Log.Write("settings save: " + ex.Message); }
    }

    public bool TryGetSort(string key, out string value)
    {
        lock (Gate) return Sorts.TryGetValue(key, out value!);
    }

    public void SetSort(string key, string value)
    {
        lock (Gate) Sorts[key] = value;
        Save();
    }

    // ---------------------------------------------------------------- password

    public bool HasPassword => PwKeyProtected.Length > 0;

    public void SetPassword(string password)
    {
        var salt = Crypto.Random(16);
        var key = Crypto.Pbkdf2(password, salt, PwIter);
        lock (Gate)
        {
            PwSalt = Crypto.B64(salt);
            PwKeyProtected = Crypto.B64(ProtectedData.Protect(key, null, DataProtectionScope.CurrentUser));
        }
        Save();
    }

    public byte[] PasswordKey() =>
        ProtectedData.Unprotect(Convert.FromBase64String(PwKeyProtected), null, DataProtectionScope.CurrentUser);

    // ---------------------------------------------------------------- trust

    public TrustedDevice? FindByFp(string fp)
    {
        lock (Gate) return Trusted.FirstOrDefault(t => t.Fp == fp);
    }

    public TrustedDevice? FindByAddress(string address)
    {
        if (address.Length == 0) return null;
        lock (Gate) return Trusted.FirstOrDefault(t => t.Address == address);
    }

    public void Trust(string fp, byte[] pub, string name, string address, string os)
    {
        lock (Gate)
        {
            // Over Wi-Fi the Bluetooth address isn't known: keep the one we have.
            var old = Trusted.FirstOrDefault(t => t.Fp == fp);
            if (address.Length == 0) address = old?.Address ?? "";
            // The same phone with a new key: its app was installed anew, and its list of sites is only here.
            if (address.Length > 0 && !SiteWays.ContainsKey(fp) && Trusted.FirstOrDefault(t => t.Address == address && t.Fp != fp) is { } before
                && SiteWays.Remove(before.Fp, out var sites)) SiteWays[fp] = sites;
            Trusted.RemoveAll(t => t.Fp == fp || (address.Length > 0 && t.Address == address));
            Trusted.Add(new TrustedDevice { Fp = fp, Pub = Crypto.B64(pub), Name = name, Address = address, Os = os, Wifi = old?.Wifi ?? "" });
        }
        SaveQuietly();
    }

    /// <summary>Remembers where a known device was reached over Wi-Fi.</summary>
    public void SetWifi(string fp, string at)
    {
        lock (Gate)
        {
            var t = Trusted.FirstOrDefault(x => x.Fp == fp);
            if (t == null || t.Wifi == at) return;
            t.Wifi = at;
        }
        SaveQuietly();
    }

    /// <summary>Keeps name/address of an already trusted device current.</summary>
    public void Touch(string fp, string name, string address)
    {
        bool changed = false;
        lock (Gate)
        {
            var t = Trusted.FirstOrDefault(x => x.Fp == fp);
            if (t == null) return;
            if (t.Name != name) { t.Name = name; changed = true; }
            if (address.Length > 0 && t.Address != address) { t.Address = address; changed = true; }
        }
        if (changed) SaveQuietly();
    }

    public void Forget(string fp)
    {
        lock (Gate) Trusted.RemoveAll(t => t.Fp == fp);
        Save();
        KeptBrowsers.Close(fp);
    }

    /// <summary>"Remove device": forgets it and everything kept for it here (nickname, saved places, sort choices).</summary>
    public void RemoveDevice(string fp, string address)
    {
        lock (Gate)
        {
            Trusted.RemoveAll(t => (fp.Length > 0 && t.Fp == fp) || (address.Length > 0 && t.Address == address));
            foreach (var key in new[] { fp, address }.Where(k => k.Length > 0))
            {
                Nicknames.Remove(key);
                Saved.Remove(key);
            }
            if (fp.Length > 0) SiteWays.Remove(fp);
            if (fp.Length > 0)
                foreach (var k in Sorts.Keys.Where(k => k.StartsWith(fp + "|", StringComparison.Ordinal)).ToList()) Sorts.Remove(k);
        }
        Save();
        if (fp.Length > 0) KeptBrowsers.Close(fp);
    }
}

/// <summary>This device's long-term ECDSA P-256 key (DPAPI-protected PKCS#8 on disk).</summary>
public sealed class Identity
{
    private readonly ECDsa _key;
    public byte[] Public { get; }
    public string Fp { get; }

    private Identity(ECDsa key)
    {
        _key = key;
        Public = Crypto.PublicBytes(key.ExportParameters(false));
        Fp = Crypto.Fingerprint(Public);
    }

    /// <summary>The saved key could not be read and a new one was made: known devices will ask for the password again.</summary>
    public static bool WasReset { get; private set; }

    public byte[] Sign(byte[] data) =>
        _key.SignData(data, HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence);

    public static Identity LoadOrCreate()
    {
        var f = Path.Combine(Log.Dir, "identity.bin");
        var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        if (File.Exists(f))
        {
            try
            {
                var pkcs8 = ProtectedData.Unprotect(File.ReadAllBytes(f), null, DataProtectionScope.CurrentUser);
                key.ImportPkcs8PrivateKey(pkcs8, out _);
                return new Identity(key);
            }
            catch (Exception ex)
            {
                // Keep the unreadable file (it may be readable again under the right Windows user) and tell the user once.
                Log.Write("identity load failed, creating new: " + ex.Message);
                try { File.Copy(f, f + $".bad-{DateTime.Now:yyyyMMdd-HHmmss}", true); } catch { }
                WasReset = true;
                key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
            }
        }
        Directory.CreateDirectory(Log.Dir);
        File.WriteAllBytes(f, ProtectedData.Protect(key.ExportPkcs8PrivateKey(), null, DataProtectionScope.CurrentUser));
        return new Identity(key);
    }
}
