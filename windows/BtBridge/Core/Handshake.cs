using System.Security.Cryptography;
using System.Text.Json.Nodes;
using static BtBridge.Core.Crypto;

namespace BtBridge.Core;

public sealed record PasswordAnswer(string Password, bool Remember);

/// <summary>Asks the user for the other device's password. Returns null when cancelled.</summary>
public delegate PasswordAnswer? AskPassword(string peerName, bool wrongBefore);

public sealed record HandshakeResult(
    RecordCodec Codec, byte[] LinkKey, string PeerName, string PeerOs, string PeerFp, byte[] PeerPub,
    string PeerApp, IReadOnlySet<string> PeerCaps);

public sealed class AuthException(string code, string message) : Exception(message)
{
    public string Code { get; } = code;
}

/// <summary>Tracks wrong passwords: 5 in a row lock password attempts for 5 minutes.</summary>
public sealed class Lockout
{
    private int _fails;
    private DateTime _until;
    private readonly object _gate = new();

    public bool Locked { get { lock (_gate) return DateTime.UtcNow < _until; } }
    public void Reset() { lock (_gate) _fails = 0; }

    public void Fail()
    {
        lock (_gate)
        {
            if (++_fails < 5) return;
            _fails = 0;
            _until = DateTime.UtcNow.AddMinutes(5);
        }
    }
}

/// <summary>
/// Only over Wi-Fi without Bluetooth: is this the device we meant? Gets its name and its (already proven) fingerprint.
/// False = the user said no.
/// </summary>
public delegate bool ConfirmPeer(string peerName, string fp);

/// <summary>PROTOCOL.md section 2.</summary>
public static class Handshake
{
    public const int Version = 2;

    /// <summary>Optional features this side understands (PROTOCOL.md section 2, "caps").</summary>
    public static readonly string[] Caps = { "clip", "notif", "resume", "ring", "battery", "update", "log", "search", "window", "browser",
        // 0.5: the separate browser takes touches (a finger drag scrolls), and a double tap arrives as one double click.
        "touch", "dbl", "tabs",
        // 0.6: big answers may come over Wi-Fi and a request may be asked again; "delete" of files that were moved to the phone.
        "bulk", "moved",
        // The contents of files may go over a USB cable (PROTOCOL.md section 10).
        "usb",
        // 0.7: the bookmarks, history and recent tabs of the separate browser ("pages", "bookmark").
        "pages",
        // 0.7: what a browser's own screen around the page needs ("ui" in screen-open): the state of the page, search in
        // it, text fields and lists, its size, the site for phones, and "downloads" in "pages".
        "web",
        // 0.7: the phone's own browser screen uses this computer's internet (PROTOCOL.md section 11).
        "net",
        // 0.16: the separate browser's tabs stay when the phone leaves them ("keep" in screen-open, "tabs-kept", "tabs-close").
        "keep",
        // 0.16: how a file that the separate browser downloads for the phone goes on ("download" event, "downloads", "download-stop").
        "dl",
        // 0.8: the separate browser's page as a live copy, which the phone draws itself ("live" in screen-open).
        "live",
        // 0.9: the computer's everyday browser ("window-url", "pc-tabs", and "pc" in screen-open).
        "pcweb",
        // 0.16: one more tab of that browser, itself, in a view that is already open ("tab-take").
        "pctab",
        // 0.9: a program's window as a list of what is in it ("outline", "outline-do").
        "outline",
        // 0.16: a document that is open in Word, to read and to change ("word", "word-do", "word-find").
        "word",
        // 0.16: the conversation in the Claude program, to read and to write in ("chat", "chat-list", "chat-do").
        "chat",
        // 0.19: what plays on this computer, in any program, and its volume ("media", "media-do").
        "media",
        // 0.19: a window of commands as text, and writing a command in it ("console", "console-do").
        "console",
        // 0.19.1: gives a phone with an older version the app of this one, when it asks ("apk").
        "apk",
        // 0.10: apps on the phone that work through the bridge ("app-open", "app-fetch", the APP record), and signing in to the
        // account in a window that is opened from the phone ("account", "account-window").
        "app",
        // 0.15: a connection that is closed on purpose says so first ("bye").
        "bye",
        // 0.15: opens a file, a folder or a link here, because the other device asked ("open").
        "open",
        // 0.21: opens a link in a chosen profile of the everyday browser ("browser-profiles", and "profile" in "open").
        "profiles",
        // 0.15: keeps a copy of the phone's list of sites with a way of their own ("sites").
        "sites",
        // 0.16: news of a newer version, and that "what's new" was already seen here ("news", "news-seen", "news-answer").
        "news",
        // 0.16: the other device shows the settings of this one, and changes them ("settings-get", "settings-set").
        "settings",
        // 0.16: for apps on the phone that work with files of this computer: a part of a file ("read" with "len"), and only some folders ("within").
        "files" };

    /// <summary>PBKDF2 rounds a peer may ask for: fewer would make a captured proof easy to crack, more would freeze us.</summary>
    public const int MinIter = 10_000, MaxIter = 5_000_000;

    /// <param name="confirm">
    /// Given when the connection is opened over Wi-Fi. There is no Bluetooth pairing to vouch for the other side there, so it
    /// must prove its identity before anything made from the password is sent to it (PROTOCOL.md section 9).
    /// </param>
    public static HandshakeResult Client(Stream s, Identity me, AppSettings st, string peerAddress, AskPassword ask, ConfirmPeer? confirm = null)
    {
        using var eph = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
        var c = Utf8(Hello(me, st, eph).ToJsonString());
        Wire.Write(s, c);

        var sBytes = Wire.Read(s);
        var sh = ParseHello(sBytes);
        var peerPub = B64(sh["id"]);
        var fp = Fingerprint(peerPub);
        var peerName = sh["name"]?.GetValue<string>() ?? "?";
        var peerOs = sh["os"]?.GetValue<string>() ?? "";

        // Trust is by key. The Bluetooth address only catches a reinstalled device, to explain the password prompt.
        var known = st.FindByFp(fp);
        var byAddress = st.FindByAddress(peerAddress);
        if (known == null && byAddress != null)
            throw new AuthException("keychanged",
                $"המפתח של \"{byAddress.Name}\" השתנה מאז הפעם הקודמת. אם התקנת אותו מחדש, לחץ \"שכח מכשיר\" ונסה שוב.");

        var (codec, linkKey, th) = Derive(eph, B64(sh["eph"]), c, sBytes, client: true);
        var pwInfo = sh["pw"] as JsonObject ?? throw new ProtocolException("הודעת פתיחה לא תקינה");
        bool trustsMe = sh["trusted"]?.GetValue<bool>() == true;
        bool needPw = !(trustsMe && known != null);
        Log.Write($"handshake with {peerName} ({peerAddress}): they trust us={trustsMe}, we trust them={known != null}");
        if (confirm != null)
        {
            if (sh["hs"] == null || !Verify(peerPub, HelloProof(c, B64(sh["eph"])), B64(sh["hs"])))
                throw new AuthException("sig", "המכשיר השני לא הוכיח מי הוא, ולכן החיבור בוויפי הופסק");
            if (needPw && sh["open"]?.GetValue<bool>() != true)
                throw new AuthException("closed", "המכשיר השני לא מקבל עכשיו מכשירים חדשים בוויפי. פתח בו את \"חיבור בוויפי\" ונסה שוב.");
            if (!confirm(peerName, fp)) throw new OperationCanceledException("בוטל");
        }
        if (needPw && pwInfo["set"]?.GetValue<bool>() == false)
            throw new AuthException("nopassword", $"ב-\"{peerName}\" עוד לא נקבעה סיסמה. קבע סיסמה שם ונסה שוב.");
        int iter = pwInfo["iter"]?.GetValue<int>() ?? 0;
        if (needPw && iter is < MinIter or > MaxIter)
            throw new ProtocolException("הגדרות הסיסמה במכשיר השני לא תקינות");

        bool wrong = false;
        for (int attempt = 0; attempt < 3; attempt++)
        {
            byte[]? key = null;
            bool remember = false;
            if (needPw)
            {
                var a = ask(peerName, wrong) ?? throw new OperationCanceledException("בוטל");
                key = Pbkdf2(a.Password, B64(pwInfo["salt"]), iter);
                remember = a.Remember;
            }
            var auth = new JsonObject
            {
                ["sig"] = B64(me.Sign(Concat(Utf8("btb-c"), th))),
                ["pw"] = key == null ? null : B64(Hmac(key, Utf8("btb-pw-c"), th)),
                ["remember"] = remember,
            };
            Wire.Write(s, codec.Seal(Rec.Json(Rec.Auth, 0, auth)));

            var (type, _, body) = Rec.Parse(codec.Open(Wire.Read(s)));
            if (type != Rec.AuthResult) throw new ProtocolException("תשובה לא צפויה");
            var res = Rec.ParseJson(body);
            if (res["ok"]?.GetValue<bool>() == true)
            {
                if (!Verify(peerPub, Concat(Utf8("btb-s"), th), B64(res["sig"])))
                    throw new AuthException("sig", "חתימת המכשיר השני לא תקינה");
                if (key != null)
                {
                    // The other side proves it knows its own password too, so we can trust it back.
                    if (!Same(B64(res["pw"]), Hmac(key, Utf8("btb-pw-s"), th)))
                        throw new AuthException("sig", "המכשיר השני לא הוכיח שהוא יודע את הסיסמה");
                    if (remember) st.Trust(fp, peerPub, peerName, peerAddress, peerOs);
                }
                else st.Touch(fp, peerName, peerAddress);
                return Result(codec, linkKey, peerName, peerOs, fp, peerPub, sh);
            }
            var err = res["err"]?.GetValue<string>() ?? "";
            if (err == "password" && needPw) { wrong = true; continue; }
            throw new AuthException(err, err switch
            {
                "password" => "סיסמה שגויה",
                "locked" => "יותר מדי ניסיונות שגויים. נסה שוב בעוד 5 דקות.",
                "nopassword" => "במכשיר השני עוד לא נקבעה סיסמה",
                _ => "האימות נכשל (" + err + ")",
            });
        }
        throw new AuthException("password", "סיסמה שגויה");
    }

    /// <param name="first">The client's first message, when it was already read.</param>
    /// <param name="wifiOpen">Null on Bluetooth. Over Wi-Fi: whether a device we don't know may connect now (PROTOCOL.md section 9).</param>
    public static HandshakeResult Server(Stream s, Identity me, AppSettings st, string peerAddress, Lockout lockout,
        byte[]? first = null, bool? wifiOpen = null)
    {
        var c = first ?? Wire.Read(s);
        var ch = ParseHello(c);
        var peerPub = B64(ch["id"]);
        var fp = Fingerprint(peerPub);
        var peerName = ch["name"]?.GetValue<string>() ?? "?";
        var peerOs = ch["os"]?.GetValue<string>() ?? "";
        bool trusted = st.FindByFp(fp) != null;

        using var eph = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
        var hello = Hello(me, st, eph);
        // The password details always go out: the client may not trust us even when we trust it.
        hello["pw"] = new JsonObject
        {
            ["salt"] = st.HasPassword ? st.PwSalt : B64(Random(16)),
            ["iter"] = st.PwIter,
            ["set"] = st.HasPassword,
        };
        hello["trusted"] = trusted;
        if (wifiOpen is { } open)
        {
            hello["open"] = open || trusted;
            // Anyone on the network can ask: a device we are about to refuse doesn't get our name.
            if (!open && !trusted) hello["name"] = "";
            hello["hs"] = B64(me.Sign(HelloProof(c, B64(hello["eph"]))));
        }
        var sBytes = Utf8(hello.ToJsonString());
        Wire.Write(s, sBytes);
        if (wifiOpen == false && !trusted)
            throw new AuthException("closed", $"מכשיר לא מוכר ({peerName}) ניסה להתחבר בוויפי כשהחלון לחיבור חדש סגור");

        var (codec, linkKey, th) = Derive(eph, B64(ch["eph"]), c, sBytes, client: false);
        for (int attempt = 0; attempt < 3; attempt++)
        {
            var (type, _, body) = Rec.Parse(codec.Open(Wire.Read(s)));
            if (type != Rec.Auth) throw new ProtocolException("תשובה לא צפויה");
            var auth = Rec.ParseJson(body);

            if (!Verify(peerPub, Concat(Utf8("btb-c"), th), B64(auth["sig"])))
                Fail(s, codec, "sig");

            var proof = auth["pw"] is JsonNode n ? Convert.FromBase64String(n.GetValue<string>()) : null;
            if (proof == null)
            {
                if (!trusted) Fail(s, codec, "password");
                st.Touch(fp, peerName, peerAddress);
                Ok(s, codec, me, th, null);
                Log.Write($"handshake with {peerName} ({peerAddress}): trusted both ways");
                return Result(codec, linkKey, peerName, peerOs, fp, peerPub, ch);
            }
            if (!st.HasPassword) Fail(s, codec, "nopassword");
            if (lockout.Locked) Fail(s, codec, "locked");

            var key = st.PasswordKey();
            if (Same(proof, Hmac(key, Utf8("btb-pw-c"), th)))
            {
                lockout.Reset();
                bool remember = auth["remember"]?.GetValue<bool>() == true;
                if (remember) st.Trust(fp, peerPub, peerName, peerAddress, peerOs);
                Ok(s, codec, me, th, Hmac(key, Utf8("btb-pw-s"), th));
                Log.Write($"handshake with {peerName} ({peerAddress}): password ok, remember={remember}, we trusted them before={trusted}");
                return Result(codec, linkKey, peerName, peerOs, fp, peerPub, ch);
            }
            lockout.Fail();
            Log.Write($"wrong password from {peerName} ({peerAddress})");
            Wire.Write(s, codec.Seal(Rec.Json(Rec.AuthResult, 0, new JsonObject { ["ok"] = false, ["err"] = "password" })));
        }
        throw new AuthException("password", "סיסמה שגויה");
    }

    // ---------------------------------------------------------------- helpers

    /// <summary>What the accepting side signs over Wi-Fi: this client's message (it holds a fresh nonce) and our one-time key.</summary>
    private static byte[] HelloProof(byte[] clientHello, byte[] eph) => Concat(Utf8("btb-h"), Sha256(clientHello), eph);

    private static JsonObject Hello(Identity me, AppSettings st, ECDiffieHellman eph)
    {
        var caps = new JsonArray();
        foreach (var cap in Caps) caps.Add(cap);
        return new JsonObject
        {
            ["v"] = Version,
            ["name"] = st.DeviceName,
            ["os"] = "windows",
            ["app"] = AppInfo.Version,
            ["caps"] = caps,
            ["id"] = B64(me.Public),
            ["eph"] = B64(PublicBytes(eph.ExportParameters(false))),
            ["nonce"] = B64(Random(32)),
        };
    }

    private static HandshakeResult Result(RecordCodec codec, byte[] linkKey, string name, string os, string fp, byte[] pub, JsonObject hello)
    {
        var caps = new HashSet<string>();
        if (hello["caps"] is JsonArray arr)
            foreach (var n in arr) if (n?.GetValue<string>() is { } cap) caps.Add(cap);
        return new HandshakeResult(codec, linkKey, name, os, fp, pub, hello["app"]?.GetValue<string>() ?? "", caps);
    }

    private static JsonObject ParseHello(byte[] b)
    {
        var o = JsonNode.Parse(b) as JsonObject ?? throw new ProtocolException("הודעת פתיחה לא תקינה");
        if (o["v"]?.GetValue<int>() != Version)
            throw new ProtocolException("גרסת הפרוטוקול במכשיר השני שונה. עדכן את שני הצדדים לאותה גרסה של גשר בלוטוס.");
        return o;
    }

    private static (RecordCodec, byte[], byte[]) Derive(ECDiffieHellman eph, byte[] peerEph, byte[] c, byte[] s, bool client)
    {
        var th = Sha256(U32(c.Length), c, U32(s.Length), s);
        var prk = Hmac(th, Ecdh(eph, peerEph));
        var c2s = Expand(prk, "btb c2s");
        var s2c = Expand(prk, "btb s2c");
        var codec = client ? new RecordCodec(c2s, s2c) : new RecordCodec(s2c, c2s);
        return (codec, Expand(prk, "btb link"), th);
    }

    private static void Ok(Stream s, RecordCodec codec, Identity me, byte[] th, byte[]? pwProof)
    {
        var o = new JsonObject
        {
            ["ok"] = true,
            ["sig"] = B64(me.Sign(Concat(Utf8("btb-s"), th))),
            ["pw"] = pwProof == null ? null : B64(pwProof),
        };
        Wire.Write(s, codec.Seal(Rec.Json(Rec.AuthResult, 0, o)));
    }

    private static void Fail(Stream s, RecordCodec codec, string err)
    {
        try { Wire.Write(s, codec.Seal(Rec.Json(Rec.AuthResult, 0, new JsonObject { ["ok"] = false, ["err"] = err }))); }
        catch { }
        throw new AuthException(err, "האימות נכשל: " + err);
    }
}

/// <summary>This program's version, sent to the other side (it offers updates and shows mismatches).</summary>
public static class AppInfo
{
    public static string Version { get; } =
        typeof(AppInfo).Assembly.GetName().Version is { } v ? $"{v.Major}.{v.Minor}.{v.Build}" : "0";

    /// <summary>-1, 0 or 1, comparing "1.2.3" strings; anything unreadable counts as oldest.</summary>
    public static int Compare(string a, string b)
    {
        static System.Version P(string s) => System.Version.TryParse(s, out var v) ? v : new System.Version(0, 0);
        return P(a).CompareTo(P(b));
    }
}
