using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// A document that is open in Word on this computer, for the phone to read and to change (PROTOCOL.md section 7, "word"). Word itself does
/// everything, in the window that the user sees: nothing is written to the file until somebody saves. The mouse and the focus don't move.
/// Every request finds the document again from its window, so nothing of Word is kept here in between.
/// </summary>
public static class WordDoc
{
    private const int MostParas = 120, MostChars = 30_000, MostWrite = 20_000;
    private const int InTable = 12, Automatic = -16777216; // wdWithInTable, wdColorAutomatic

    /// <summary>One at a time: Word answers one question after the other anyway.</summary>
    private static readonly SemaphoreSlim Gate = new(1, 1);

    /// <summary>What was read last of each window. A document with many pictures takes a second and more, so it isn't read every time.</summary>
    private sealed record Seen(string Tag, string All, int At, int N, long When, long Took);
    private static readonly Dictionary<IntPtr, Seen> Last = new();

    private static readonly JsonSerializerOptions Plain = new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    /// <summary>Word stays in memory after the user closed it as long as somebody holds a part of it. So all of it is let go soon.</summary>
    private static readonly Timer LetGo = new(_ => { GC.Collect(); GC.WaitForPendingFinalizers(); });

    // ---------------------------------------------------------------- the requests

    /// <summary>"word": <paramref name="n"/> paragraphs from <paramref name="at"/>, or only that nothing changed since <paramref name="have"/>.</summary>
    public static Task<JsonObject> ReadAsync(IntPtr h, int at, int n, string? have, bool first)
    {
        if (first) AppWindows.Prepare(h);
        return Work(h, 12, () => Again(() => Read(h, at, n, have)));
    }

    /// <summary>"word-do": changes the document.</summary>
    public static Task<JsonObject> DoAsync(IntPtr h, JsonObject req)
    {
        if (Native.IsHigher(h)) throw new RemoteException("denied", "וורד רץ כמנהל, ולכן ווינדוס לא מאפשר לשלוט בו מכאן");
        // Saving to a slow place takes time, and Word may also ask something first.
        return Work(h, req["a"]?.GetValue<string>() == "save" ? 25 : 12, () => Do(h, req));
    }

    /// <summary>"word-find": the window in which <paramref name="path"/> is open. It was opened just now, so it may need some seconds.</summary>
    public static async Task<JsonObject> FindAsync(string path)
    {
        for (int i = 0; i < 16; i++)
        {
            var found = await Task.Run(() => Find(path)).ConfigureAwait(false);
            if (found != IntPtr.Zero) return new JsonObject { ["ok"] = true, ["h"] = found.ToInt64(), ["title"] = Native.Title(found) };
            await Task.Delay(500).ConfigureAwait(false);
        }
        throw new RemoteException("notfound", "המסמך עוד לא נפתח בוורד");
    }

    private static async Task<JsonObject> Work(IntPtr h, int seconds, Func<JsonObject> what)
    {
        if (!Native.IsWindow(h)) throw new RemoteException("notfound", "החלון כבר נסגר");
        const string noAnswer = "וורד לא עונה כרגע. ייתכן שפתוח בו חלון עם שאלה, במחשב.";
        if (!await Gate.WaitAsync(TimeSpan.FromSeconds(8)).ConfigureAwait(false)) throw new RemoteException("busy", noAnswer);
        var work = Task.Run(() =>
        {
            try { return what(); }
            finally
            {
                Gate.Release();
                LetGo.Change(20_000, Timeout.Infinite);
            }
        });
        try { return await work.WaitAsync(TimeSpan.FromSeconds(seconds)).ConfigureAwait(false); }
        catch (TimeoutException)
        {
            _ = work.ContinueWith(t => _ = t.Exception, TaskContinuationOptions.OnlyOnFaulted);
            throw new RemoteException("busy", noAnswer);
        }
        catch (Exception ex) when (ex is COMException or InvalidCastException or Microsoft.CSharp.RuntimeBinder.RuntimeBinderException)
        {
            if (!Native.IsWindow(h)) throw new RemoteException("notfound", "החלון כבר נסגר");
            Log.Write($"word: {ex.GetType().Name} 0x{ex.HResult:X8}");
            throw IsBusy(ex) ? new RemoteException("busy", noAnswer) : new RemoteException("io", "וורד לא קיבל את הפעולה. אפשר לנסות בתצוגת התמונה.");
        }
    }

    /// <summary>Word refused to listen just now (somebody types, or a window of it is open). Nothing was done.</summary>
    private static bool IsBusy(Exception ex) => (uint)ex.HResult is 0x80010001 or 0x8001010A;

    private static T Again<T>(Func<T> f)
    {
        for (int i = 0; ; i++)
            try { return f(); }
            catch (COMException ex) when (IsBusy(ex) && i < 12) { Thread.Sleep(250); }
    }

    // ---------------------------------------------------------------- finding Word

    private delegate bool Each(IntPtr h, IntPtr l);
    [DllImport("user32.dll")] private static extern bool EnumChildWindows(IntPtr parent, Each f, IntPtr l);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetClassName(IntPtr h, StringBuilder s, int n);
    [DllImport("oleacc.dll")] private static extern int AccessibleObjectFromWindow(IntPtr h, uint what, ref Guid iid, [MarshalAs(UnmanagedType.IDispatch)] out object o);

    private static string ClassOf(IntPtr h)
    {
        var s = new StringBuilder(64);
        GetClassName(h, s, s.Capacity);
        return s.ToString();
    }

    /// <summary>Word's own object of this window. Null when no document is open in it.</summary>
    private static dynamic? WindowOf(IntPtr h)
    {
        object? found = null;
        EnumChildWindows(h, (c, _) =>
        {
            if (ClassOf(c) != "_WwG") return true;
            var dispatch = new Guid("00020400-0000-0000-C000-000000000046");
            if (AccessibleObjectFromWindow(c, 0xFFFFFFF0, ref dispatch, out var o) < 0) return true;
            found = o;
            return false;
        }, IntPtr.Zero);
        return found;
    }

    private static dynamic DocOf(IntPtr h) => (WindowOf(h) ?? throw new RemoteException("noword", "אין בחלון הזה מסמך פתוח של וורד")).Document;

    private static IntPtr Find(string path)
    {
        var all = new List<IntPtr>();
        Native.EnumWindows((h, _) => { if (Native.IsWindowVisible(h) && ClassOf(h) == "OpusApp") all.Add(h); return true; }, IntPtr.Zero);
        var named = new List<IntPtr>();
        foreach (var h in all)
        {
            try
            {
                if (Native.IsHigher(h)) continue;
                dynamic? w = WindowOf(h);
                if (w == null) continue;
                string full = w.Document.FullName;
                if (string.Equals(full, path, StringComparison.OrdinalIgnoreCase)) return h;
                // A folder that is kept in the cloud too: Word tells its address there.
                if (full.StartsWith("http", StringComparison.OrdinalIgnoreCase) && string.Equals((string)w.Document.Name, Path.GetFileName(path), StringComparison.OrdinalIgnoreCase)) named.Add(h);
            }
            catch (Exception ex) when (ex is COMException or InvalidCastException or Microsoft.CSharp.RuntimeBinder.RuntimeBinderException) { } // still opening
        }
        LetGo.Change(20_000, Timeout.Infinite);
        return named.Count == 1 ? named[0] : IntPtr.Zero;
    }

    // ---------------------------------------------------------------- reading

    /// <summary>The text of every paragraph, as Word has it. The end of a cell has one more sign, that comes out before the next paragraph.</summary>
    internal static string[] Split(string all)
    {
        var l = all.Split('\r');
        return l.Take(l.Length - 1).Select(s => s.TrimStart('\a')).ToArray();
    }

    internal static string Mark(string text) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(text)), 0, 6);

    /// <summary>Why it can't be changed from here. Null: it can.</summary>
    private static string? Closed(dynamic doc)
    {
        if ((int)doc.ProtectionType != -1) return "המסמך מוגן או פתוח בתצוגה מוגנת, ולכן אפשר רק לקרוא אותו. כדי לערוך, לוחצים במחשב על \"אפשר עריכה\".";
        if ((bool)doc.ReadOnly) return "המסמך פתוח במחשב לקריאה בלבד.";
        if ((bool)doc.TrackRevisions) return "במסמך פועל \"מעקב אחר שינויים\", ולכן עורכים אותו רק במחשב.";
        return null;
    }

    private static JsonObject Read(IntPtr h, int at, int n, string? have)
    {
        var began = Environment.TickCount64;
        dynamic doc = DocOf(h);
        string all = doc.Content.Text;
        bool saved = doc.Saved;
        string? why = Closed(doc);
        var state = Mark(all) + saved + why;
        Seen? seen;
        lock (Last) Last.TryGetValue(h, out seen);
        if (have != null && seen != null && seen.Tag == have && seen.All == state && seen.At == at && seen.N == n && began - seen.When < seen.Took * 15)
            return new JsonObject { ["ok"] = true, ["tag"] = have, ["same"] = true };

        var texts = Split(all);
        int count = doc.Paragraphs.Count;
        // Then a number of a paragraph here isn't its number there.
        if (count != texts.Length || count == 0) throw new RemoteException("noword", "המסמך הזה בנוי בצורה שאי אפשר להציג כאן");

        int from = Math.Clamp(at, 0, count - 1);
        int to = from, size = texts[from].Length;
        while (to + 1 < count && to + 1 - from < Math.Clamp(n, 1, MostParas) && size + texts[to + 1].Length < MostChars) size += texts[++to].Length;

        // A row of a table comes whole.
        (int start, int end) = ((int, int))Edges(doc, from, to);
        from = start == 0 ? 0 : (int)doc.Range(0, start).Paragraphs.Count;
        dynamic part = doc.Range(start, end);
        int many = part.Paragraphs.Count;
        var paras = WordXml.Read((string)part.WordOpenXML);

        var items = new JsonArray();
        for (int i = 0; i < many && from + i < count; i++)
        {
            var text = texts[from + i];
            var p = i < paras.Count ? paras[i] : new WordXml.Para();
            var o = p.Json;
            o["r"] = Mark(text);
            if (!p.RowEnd && !WordXml.Same(p.Text, text))
            {
                // It can be read, and changed only as a whole.
                o["ro"] = true;
                if (p.Text.Length == 0 && text.Length > 0) o["x"] = new JsonArray(new JsonObject { ["t"] = text.Replace('\v', '\n') });
            }
            if (p.InList)
            {
                string sign = Sign(part, i + 1);
                o["li"] = sign;
            }
            items.Add(o);
        }
        var res = new JsonObject { ["ok"] = true, ["title"] = (string)doc.Name, ["at"] = from, ["count"] = count, ["saved"] = saved, ["items"] = items };
        if (why != null) res["why"] = why;
        var tag = Mark(res.ToJsonString(Plain));
        lock (Last)
        {
            foreach (var gone in Last.Keys.Where(x => !Native.IsWindow(x)).ToList()) Last.Remove(gone);
            Last[h] = new Seen(tag, state, at, n, Environment.TickCount64, Environment.TickCount64 - began);
        }
        if (tag == have) return new JsonObject { ["ok"] = true, ["tag"] = tag, ["same"] = true };
        res["tag"] = tag;
        return res;
    }

    private static (int Start, int End) Edges(dynamic doc, int from, int to)
    {
        dynamic a = doc.Paragraphs[from + 1].Range, b = doc.Paragraphs[to + 1].Range;
        int start = a.Start, end = b.End;
        if ((bool)a.Information[InTable]) start = Math.Min(start, (int)Row(doc, a).Start);
        if ((bool)b.Information[InTable]) end = Math.Max(end, (int)Row(doc, b).End);
        return (start, end);
    }

    /// <summary>The whole row around it, of the outermost table.</summary>
    private static dynamic Row(dynamic doc, dynamic r)
    {
        // After a table that is inside a cell there is always one more paragraph in that cell.
        for (int i = 0; i < 6 && (int)r.Tables[1].NestingLevel > 1; i++)
        {
            int after = r.Tables[1].Range.End;
            r = doc.Range(after, after);
        }
        try { return r.Rows[1].Range; }
        catch (COMException ex) when (!IsBusy(ex)) { return r.Tables[1].Range; } // cells that go over some rows: there are no single rows
    }

    /// <summary>What stands before a line of a list: its number, or a dot.</summary>
    private static string Sign(dynamic part, int i)
    {
        string? s = part.Paragraphs[i].Range.ListFormat.ListString;
        // Dots come as signs of a special font, that the phone doesn't have.
        return string.IsNullOrWhiteSpace(s) || s.Length == 1 && !char.IsLetterOrDigit(s[0]) ? "•" : s;
    }

    // ---------------------------------------------------------------- changing

    private static JsonObject Do(IntPtr h, JsonObject req)
    {
        var act = req["a"]?.GetValue<string>() ?? "";
        dynamic doc = Again(() => (object)DocOf(h));
        // The last read is no longer how it is, also when only the looks change.
        lock (Last) Last.Remove(h);
        if (Again(() => (string?)Closed(doc)) is { } why) throw new RemoteException("readonly", why);
        switch (act)
        {
            case "undo" or "redo":
                if (!(bool)(act == "undo" ? doc.Undo(1) : doc.Redo(1))) throw new RemoteException("nothing", act == "undo" ? "אין מה לבטל" : "אין מה להחזיר");
                return new JsonObject { ["ok"] = true };
            case "save":
                // The first time Word asks where to, in a window on the computer.
                if (((string)doc.Path).Length == 0) throw new RemoteException("nofile", "המסמך הזה עוד לא נשמר אף פעם. בפעם הראשונה שומרים אותו במחשב, ובוחרים לו שם.");
                if (!(bool)doc.Saved) doc.Save();
                if (!(bool)doc.Saved) throw new RemoteException("io", "המסמך לא נשמר. כדאי לבדוק במחשב.");
                return new JsonObject { ["ok"] = true };
        }

        var texts = Split(Again(() => (string)doc.Content.Text));
        int p = Place(texts, req["p"]?.GetValue<int>() ?? -1, req["r"]?.GetValue<string>() ?? "");
        dynamic range = Again(() => (object)doc.Paragraphs[p + 1].Range);
        int from = req["from"]?.GetValue<int>() ?? 0, len = req["len"]?.GetValue<int>() ?? 0;
        if (from < 0 || len < 0 || from + len > texts[p].Length) throw new RemoteException("stale", Changed);
        var value = req["v"]?.GetValue<string>() ?? "";
        // One thing in Word, and so one step to undo.
        if (act == "text") Write(doc, range, texts, p, from, len, value);
        else AsOne((object)doc, () => Change(doc, range, texts[p], act, from, len, value));
        var now = Split((string)doc.Content.Text);
        var res = new JsonObject { ["ok"] = true, ["p"] = p, ["count"] = now.Length };
        if (p < now.Length) res["r"] = Mark(now[p]);
        return res;
    }

    /// <summary>Some steps that the user undoes together. Word can do that only for the document that is in front of its others.</summary>
    private static void AsOne(dynamic doc, Action what)
    {
        dynamic app = doc.Application;
        bool one = false;
        try
        {
            if ((string)app.ActiveDocument.FullName == (string)doc.FullName)
            {
                app.UndoRecord.StartCustomRecord("שינוי מהטלפון");
                one = true;
            }
        }
        catch (COMException ex) when (!IsBusy(ex)) { } // then they are undone one by one
        try { what(); }
        finally { if (one) app.UndoRecord.EndCustomRecord(); }
    }

    private static void Change(dynamic doc, dynamic range, string text, string act, int from, int len, string value)
    {
        switch (act)
        {
            case "bold" or "italic" or "underline" or "color" or "size": Letters(Part(doc, range, text, from, len), act, value); break;
            case "style":
                range.Style = value switch { "" => -1, "h1" => -2, "h2" => -3, "h3" => -4, "title" => -63, _ => throw new RemoteException("bad", "הסגנון הזה לא מוכר") };
                break;
            case "align": Align(range, value); break;
            case "list": List(range.ListFormat, value); break;
            case "remove":
                if ((bool)range.Information[InTable]) throw new RemoteException("bad", "אי אפשר למחוק פסקה בתוך טבלה. אפשר למחוק את הטקסט שבה.");
                range.Delete();
                break;
            default: throw new RemoteException("unsupported", "הפעולה הזו לא מוכרת");
        }
    }

    private const string Changed = "המסמך השתנה במחשב בינתיים. נסה שוב.";

    /// <summary>Where the paragraph is now. One that was changed on the computer meanwhile isn't written over.</summary>
    internal static int Place(string[] texts, int p, string mark)
    {
        if (p >= 0 && p < texts.Length && Mark(texts[p]) == mark) return p;
        var same = Enumerable.Range(0, texts.Length).Where(i => Mark(texts[i]) == mark).Take(2).ToList();
        return same.Count == 1 ? same[0] : throw new RemoteException("stale", Changed);
    }

    /// <summary>
    /// The part of a paragraph from the letter <paramref name="from"/>. The places in Word also count what isn't seen (the address of a
    /// link), so in a paragraph that has such things its letters are asked for one by one.
    /// </summary>
    private static dynamic Part(dynamic doc, dynamic range, string text, int from, int len)
    {
        int start = range.Start, end = (int)range.End - 1;
        if (len == 0 && from == 0 && text.Length > 0) return doc.Range(start, end);
        if (end - start == text.Length) return doc.Range(start + from, start + from + len);
        int a = from >= text.Length ? end : (int)range.Characters[from + 1].Start;
        return doc.Range(a, len == 0 ? a : (int)range.Characters[from + len].End);
    }

    private static void Write(dynamic doc, dynamic range, string[] texts, int p, int from, int len, string value)
    {
        if (value.Length > MostWrite) throw new RemoteException("bad", "הטקסט ארוך מדי");
        var text = texts[p];
        value = new string(value.Replace("\r\n", "\n").Where(c => c is '\n' or '\t' || !char.IsControl(c)).ToArray()).Replace('\n', '\r');
        if (len == 0 && value.Length == 0) return;
        dynamic part = from == 0 && len == 0 ? doc.Range((int)range.Start, (int)range.Start) : Part(doc, range, text, from, len);
        part.Text = value;
        // Did exactly this happen, and nothing else? Across the edge of a link, for example, Word may take more than it was told.
        var want = Split(text[..from] + value + text[(from + len)..] + "\r");
        var now = Split((string)doc.Content.Text);
        if (now.Length == texts.Length + want.Length - 1 && now.Skip(p).Take(want.Length).SequenceEqual(want)) return;
        doc.Undo(1);
        Log.Write("word: a change came out different, and was taken back");
        throw new RemoteException("fixed", "כאן אי אפשר לשנות מהטלפון (למשל, על הגבול של קישור). השינוי בוטל.");
    }

    /// <summary>Hebrew letters have their own boldness, slant and size ("Bi"). Without those nothing would be seen on them.</summary>
    private static void Letters(dynamic part, string act, string value)
    {
        dynamic font = part.Font;
        int on = value == "1" ? 1 : 0;
        switch (act)
        {
            case "bold": font.Bold = on; font.BoldBi = on; break;
            case "italic": font.Italic = on; font.ItalicBi = on; break;
            case "underline": font.Underline = on; break;
            case "size":
                if (!float.TryParse(value, System.Globalization.CultureInfo.InvariantCulture, out var z) || z is < 1 or > 400) throw new RemoteException("bad", "גודל לא תקין");
                font.Size = z;
                font.SizeBi = z;
                break;
            case "color":
                if (value.Length == 0) { font.Color = Automatic; break; }
                if (value.Length != 6 || !int.TryParse(value, System.Globalization.NumberStyles.HexNumber, null, out var c)) throw new RemoteException("bad", "צבע לא תקין");
                font.Color = (c & 0xFF) << 16 | c & 0xFF00 | c >> 16; // Word has the blue first
                break;
        }
    }

    /// <summary><paramref name="side"/> is the side that is seen. In Hebrew paragraphs Word may call it by the other name, so it is checked.</summary>
    private static void Align(dynamic range, string side)
    {
        int to = side switch { "l" => 0, "c" => 1, "r" => 2, "j" => 3, _ => throw new RemoteException("bad", "היישור הזה לא מוכר") };
        range.ParagraphFormat.Alignment = to;
        if (to is not (0 or 2)) return;
        var now = WordXml.Read((string)range.WordOpenXML).FirstOrDefault()?.Json["al"]?.GetValue<string>();
        if (now is "l" or "r" && now != side) range.ParagraphFormat.Alignment = 2 - to;
    }

    private static void List(dynamic format, string value)
    {
        int now = format.ListType; // 0 none, 2 dots, 3 and 4 numbers
        switch (value)
        {
            case "": if (now != 0) format.RemoveNumbers(); break;
            // Asked for twice, Word takes it off.
            case "dots": if (now != 2) format.ApplyBulletDefault(); break;
            case "numbers": if (now is not (3 or 4)) format.ApplyNumberDefault(); break;
            default: throw new RemoteException("bad", "הרשימה הזו לא מוכרת");
        }
    }
}
