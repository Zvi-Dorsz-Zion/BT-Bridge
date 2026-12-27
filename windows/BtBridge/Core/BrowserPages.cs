using System.Runtime.InteropServices;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// The bookmarks, history and recent tabs of the separate browser, for the phone's screens (PROTOCOL.md section 7,
/// "pages"). They are read from the browser itself, so whatever its account syncs is there too. Passwords are never read:
/// the browser fills them in by itself, in the page.
/// Only web addresses leave this computer: Edge puts addresses of the user's local files in a new profile's history.
/// </summary>
public static class BrowserPages
{
    private const int HistoryPage = 100;
    private const int MaxUrl = 2000, MaxTitle = 200;

    public static bool IsWeb(string? url) => url != null && url.Length <= MaxUrl
        && (url.StartsWith("http://", StringComparison.OrdinalIgnoreCase) || url.StartsWith("https://", StringComparison.OrdinalIgnoreCase));

    /// <param name="prefer">"edge" or "chrome": whose pages.</param>
    public static async Task<JsonObject> HandleAsync(string prefer, string downloadDir, JsonObject req)
    {
        if (req["op"]?.GetValue<string>() == "bookmark")
        {
            if (req["remove"]?.GetValue<string>() is { Length: > 0 } id)
                return await Inside(prefer, downloadDir, Bookmarks, RemoveScript(id, req["url"]?.GetValue<string>() ?? "")).ConfigureAwait(false);
            var url = req["url"]?.GetValue<string>();
            if (!IsWeb(url)) throw new RemoteException("denied", "אפשר לשמור בסימניות רק כתובת של אתר");
            return await Inside(prefer, downloadDir, Bookmarks, AddScript(url!, Cut(req["title"]?.GetValue<string>()))).ConfigureAwait(false);
        }
        switch (req["what"]?.GetValue<string>())
        {
            case "bookmarks":
                return await Inside(prefer, downloadDir, Bookmarks, TreeScript).ConfigureAwait(false);
            case "history":
            {
                int offset = Math.Max(0, req["offset"]?.GetValue<int>() ?? 0);
                var words = (req["q"]?.GetValue<string>() ?? "").Split(' ', StringSplitOptions.RemoveEmptyEntries).Take(6).ToArray();
                return await Task.Run(() => History(Exe(prefer), words, offset)).ConfigureAwait(false);
            }
            case "downloads":
                return await Task.Run(() => Downloads(Exe(prefer))).ConfigureAwait(false);
            case "recent":
                return await Recent(prefer, downloadDir).ConfigureAwait(false);
            default:
                throw new RemoteException("unsupported", "הפעולה הזו לא קיימת בגרסה שבמחשב");
        }
    }

    private static string Exe(string prefer) => BrowserHost.FindBrowser(prefer)
        ?? throw new RemoteException("notfound", "לא נמצא במחשב דפדפן אדג' או כרום");

    private static string Cut(string? s) => s == null ? "" : s.Length > MaxTitle ? s[..MaxTitle] : s;

    // ---------------------------------------------------------------- through the browser's own pages

    /// <summary>The browser's bookmarks page (Edge leads from here to its own). Only in it do scripts reach the bookmarks.</summary>
    private const string Bookmarks = "chrome://bookmarks/";
    private const string SyncedTabs = "chrome://history/syncedTabs";

    /// <summary>
    /// Runs a script inside one of the browser's own pages, in a background tab that closes right after. The script
    /// returns JSON; {"err":…} is a failure.
    /// </summary>
    private static async Task<JsonObject> Inside(string prefer, string downloadDir, string page, string script)
    {
        string text;
        using (var tab = await BackgroundTab.OpenAsync(prefer, downloadDir, page).ConfigureAwait(false))
            text = await tab.Eval(script).ConfigureAwait(false);
        JsonObject? o = null;
        try { o = JsonNode.Parse(text) as JsonObject; } catch (JsonException) { }
        if (o == null || o["err"] != null)
        {
            Log.Write($"browser pages {page}: {o?["err"]?.ToString() ?? "no answer"}");
            throw new RemoteException("io", "הדפדפן במחשב לא נתן את הרשימה. נסה שוב.");
        }
        o["ok"] = true;
        return o;
    }

    /// <summary>
    /// All the bookmarks at once: moving between folders and searching then need no more requests. Cut to what fits in one
    /// record. "local": a folder kept only on this computer, next to the account's one with the same name.
    /// </summary>
    private const string TreeScript = """
        (async()=>{try{
        const t=await chrome.bookmarks.getTree();let left=900000,more=false;
        const cut=s=>(s||'').slice(0,200);
        const list=(a,d)=>{const r=[];
          for(const x of a||[]){
            if(more)break;
            const o={id:x.id,title:cut(x.title)};
            if(x.url){if(!/^https?:/i.test(x.url)||x.url.length>2000)continue;o.url=x.url}
            else if(d>=20)continue;
            if((left-=JSON.stringify(o).length+12)<0){more=true;break}
            if(!x.url)o.items=list(x.children,d+1);
            r.push(o)}
          return r};
        const top=t[0].children,account=top.some(x=>x.syncing);
        const items=top.map(x=>{const o=list([x],0)[0];if(o&&account&&!x.syncing)o.local=true;return o})
          .filter(o=>o&&o.items&&o.items.length);
        return JSON.stringify({items,account,more})
        }catch(e){return JSON.stringify({err:String(e)})}})()
        """;

    /// <summary>A page that is already in the bookmarks isn't added twice. A new one goes to "other bookmarks", of the account if there is one.</summary>
    private static string AddScript(string url, string title) => $$$"""
        (async()=>{try{
        const url={{{Js(url)}}},title={{{Js(title)}}};
        if((await chrome.bookmarks.search({url})).length)return JSON.stringify({had:true});
        const top=(await chrome.bookmarks.getTree())[0].children;
        const to=top.find(x=>x.syncing&&x.folderType==='other')||top.find(x=>x.folderType==='other');
        const o={title:title||url,url};if(to)o.parentId=to.id;
        await chrome.bookmarks.create(o);
        return JSON.stringify({had:false})
        }catch(e){return JSON.stringify({err:String(e)})}})()
        """;

    /// <summary>One bookmark only, never a folder, and only if it is still the one the phone showed.</summary>
    private static string RemoveScript(string id, string url) => $$$"""
        (async()=>{try{
        const id={{{Js(id)}}},url={{{Js(url)}}};
        const x=(await chrome.bookmarks.get(id).catch(()=>[]))[0];
        if(!x)return JSON.stringify({gone:true});
        if(!x.url||x.url!==url)return JSON.stringify({err:'another bookmark'});
        await chrome.bookmarks.remove(id);
        return JSON.stringify({gone:true})
        }catch(e){return JSON.stringify({err:String(e)})}})()
        """;

    /// <summary>
    /// The tabs open on the account's other devices. Chrome gives them through its history page's own code; Edge (and
    /// older Chrome) answers a message. Times come in three units there, and leave as milliseconds since 1970.
    /// </summary>
    private const string DevicesScript = """
        (async()=>{try{
        let s=null;
        if(location.protocol==='chrome:')try{
          const m=await import('chrome://history/history.js');
          s=(await m.foreignSessionBrowserProxyFactory.getInstance().handler.getForeignSessions()).sessions
        }catch(e){}
        if(!s)s=await new Promise(done=>{
          const id='btb'+Date.now();window.cr=window.cr||{};const old=window.cr.webUIResponse;
          window.cr.webUIResponse=function(i,ok,v){if(i===id)done(ok?v:[]);else if(old)old.apply(this,arguments)};
          setTimeout(()=>done([]),4000);chrome.send('getForeignSessions',[id])});
        const ms=t=>!t?0:t>1e16?t/1000-11644473600000:t<1e11?t*1000:t;
        const devices=(s||[]).slice(0,20).map(d=>({
          name:String(d.name||'').slice(0,100),at:Math.round(ms(d.timestamp)),
          tabs:(d.windows||[]).flatMap(w=>w.tabs||[])
            .map(t=>({title:String(t.title||'').slice(0,200),url:String(t.url&&t.url.url||t.url||'')}))
            .filter(t=>/^https?:/i.test(t.url)&&t.url.length<=2000).slice(0,100)})).filter(d=>d.tabs.length);
        return JSON.stringify({devices})
        }catch(e){return JSON.stringify({err:String(e)})}})()
        """;

    /// <summary>A text as a script writes it, quotes included.</summary>
    private static string Js(string s) => JsonSerializer.Serialize(s);

    private static async Task<JsonObject> Recent(string prefer, string downloadDir)
    {
        var closed = new JsonArray();
        foreach (var t in BrowserHost.ClosedTabs(Exe(prefer)))
            closed.Add(new JsonObject { ["title"] = Cut(t.Title), ["url"] = t.Url, ["at"] = t.At.ToUnixTimeMilliseconds() });
        JsonObject o;
        // The tabs closed here are known anyway: a browser that didn't give the other devices must not hide them.
        try { o = await Inside(prefer, downloadDir, SyncedTabs, DevicesScript).ConfigureAwait(false); }
        catch (Exception ex) when (closed.Count > 0)
        {
            Log.Write("browser devices: " + ex.Message);
            o = new JsonObject { ["ok"] = true, ["devices"] = new JsonArray() };
        }
        o["closed"] = closed;
        return o;
    }

    // ---------------------------------------------------------------- downloads

    /// <summary>
    /// The files that were downloaded in the browser, the newest first: those since this program started, and older ones
    /// from the browser's history. The files themselves are brought to the phone in the usual way, by their path.
    /// </summary>
    private static JsonObject Downloads(string exe)
    {
        var items = new JsonArray();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var d in BrowserHost.DownloadsOf(exe))
            if (seen.Add(d.Path) || d.State != "done") items.Add(ToJson(d));
        var sql = $"SELECT target_path, tab_url, start_time FROM downloads WHERE state = 1 AND target_path <> '' ORDER BY start_time DESC LIMIT {HistoryPage}";
        foreach (var (path, url, at) in ReadHistory(exe, sql))
            if (seen.Add(path))
                items.Add(ToJson(new BrowserHost.Download { Name = Path.GetFileName(path), Path = path, Url = url, State = "done", At = DateTimeOffset.FromUnixTimeMilliseconds(Ms(at)) }));
        return new JsonObject { ["ok"] = true, ["items"] = items };
    }

    /// <summary>"state": "run", "done", "fail", or "gone" when the file isn't there any more. "m" is the file's own date.</summary>
    internal static JsonObject ToJson(BrowserHost.Download d)
    {
        var file = d.State == "done" ? new FileInfo(d.Path) : null;
        bool there = file?.Exists == true;
        return new JsonObject
        {
            ["name"] = d.Name, ["path"] = d.Path, ["url"] = IsWeb(d.Url) ? d.Url : "", ["at"] = d.At.ToUnixTimeMilliseconds(),
            ["state"] = file != null && !there ? "gone" : d.State,
            ["size"] = there ? file!.Length : d.Total, ["got"] = d.Got, ["speed"] = d.State == "run" ? d.Speed : 0, ["id"] = d.Guid,
            ["m"] = there ? new DateTimeOffset(file!.LastWriteTimeUtc).ToUnixTimeMilliseconds() : 0,
        };
    }

    // ---------------------------------------------------------------- history

    /// <summary>The browser's times: microseconds since 1601 → milliseconds since 1970.</summary>
    private static long Ms(long at) => at / 1000 - 11_644_473_600_000;

    /// <summary>Rows from the browser's history file, whether or not the browser is running. None when there is no file yet.</summary>
    private static List<(string, string, long)> ReadHistory(string exe, string sql, params string[] args)
    {
        var file = Path.Combine(BrowserHost.ProfileFor(exe), "Default", "History");
        if (!File.Exists(file)) return new();
        // The browser may be writing at this very moment, and then the file reads as damaged.
        for (int i = 0; ; i++)
            try { return SqliteFile.Read(file, sql, args); }
            catch (IOException ex) when (i < 4)
            {
                Log.Write("browser history: " + ex.Message);
                Thread.Sleep(250);
            }
    }

    /// <summary>
    /// Each page once, by its last visit. Read from the browser's history file, which has the same form in Edge and Chrome;
    /// the browser writes a visit there within some seconds. Works whether or not the browser is running.
    /// </summary>
    private static JsonObject History(string exe, string[] words, int offset)
    {
        var items = new JsonArray();
        var sql = "SELECT url, title, last_visit_time FROM urls WHERE hidden = 0 AND last_visit_time > 0"
            + $" AND length(url) <= {MaxUrl} AND (url LIKE 'http://%' OR url LIKE 'https://%')"
            + string.Concat(words.Select((_, i) => $" AND (title LIKE ?{i + 1} ESCAPE '\\' OR url LIKE ?{i + 1} ESCAPE '\\')"))
            + $" ORDER BY last_visit_time DESC, id DESC LIMIT {HistoryPage + 1} OFFSET {offset}";
        var like = words.Select(w => "%" + w.Replace("\\", "\\\\").Replace("%", "\\%").Replace("_", "\\_") + "%").ToArray();
        var rows = ReadHistory(exe, sql, like);
        bool more = rows.Count > HistoryPage;
        foreach (var (url, title, at) in rows.Take(HistoryPage))
            items.Add(new JsonObject { ["url"] = url, ["title"] = Cut(title), ["at"] = Ms(at) });
        return new JsonObject { ["ok"] = true, ["items"] = items, ["more"] = more };
    }

    /// <summary>Reads an SQLite file with the library that is part of Windows.</summary>
    private static class SqliteFile
    {
        private const int Ok = 0, Row = 100, Done = 101;
        private static readonly IntPtr Copy = new(-1); // SQLITE_TRANSIENT: the library keeps its own copy of the text

        /// <summary>Rows of (text, text, number). The browser keeps the file locked, so it is opened as one that doesn't change, without locks.</summary>
        public static List<(string, string, long)> Read(string file, string sql, string[] args)
        {
            var uri = "file:///" + string.Join("/", file.Replace('\\', '/').Split('/').Select(Uri.EscapeDataString)) + "?immutable=1";
            IntPtr db = IntPtr.Zero, st = IntPtr.Zero;
            try
            {
                Check(sqlite3_open_v2(Z(uri), out db, 0x1 | 0x40 /* read only, the name is an address */, IntPtr.Zero));
                Check(sqlite3_prepare_v2(db, Z(sql), -1, out st, IntPtr.Zero));
                for (int i = 0; i < args.Length; i++) Check(sqlite3_bind_text(st, i + 1, Z(args[i]), -1, Copy));
                var rows = new List<(string, string, long)>();
                int rc;
                while ((rc = sqlite3_step(st)) == Row) rows.Add((Text(st, 0), Text(st, 1), sqlite3_column_int64(st, 2)));
                if (rc != Done) Check(rc);
                return rows;
            }
            finally
            {
                if (st != IntPtr.Zero) sqlite3_finalize(st);
                if (db != IntPtr.Zero) sqlite3_close(db); // also after a failed open
            }
        }

        private static void Check(int rc) { if (rc != Ok) throw new IOException("sqlite " + rc); }
        private static byte[] Z(string s) => System.Text.Encoding.UTF8.GetBytes(s + "\0");
        private static string Text(IntPtr st, int col) => Marshal.PtrToStringUTF8(sqlite3_column_text(st, col)) ?? "";

        private const string Dll = "winsqlite3.dll";
        [DllImport(Dll)] private static extern int sqlite3_open_v2(byte[] file, out IntPtr db, int flags, IntPtr vfs);
        [DllImport(Dll)] private static extern int sqlite3_prepare_v2(IntPtr db, byte[] sql, int bytes, out IntPtr st, IntPtr tail);
        [DllImport(Dll)] private static extern int sqlite3_bind_text(IntPtr st, int index, byte[] text, int bytes, IntPtr free);
        [DllImport(Dll)] private static extern int sqlite3_step(IntPtr st);
        [DllImport(Dll)] private static extern IntPtr sqlite3_column_text(IntPtr st, int col);
        [DllImport(Dll)] private static extern long sqlite3_column_int64(IntPtr st, int col);
        [DllImport(Dll)] private static extern int sqlite3_finalize(IntPtr st);
        [DllImport(Dll)] private static extern int sqlite3_close(IntPtr db);
    }
}
