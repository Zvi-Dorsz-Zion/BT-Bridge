using System.Text.Json;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>What the viewer's browser screen shows around a tab (PROTOCOL.md section 7, "web").</summary>
internal sealed class PageState
{
    public PageWatch? Watch;
    /// <summary>The live copy of the tab, if the viewer can draw one.</summary>
    public LivePage? Live;
    /// <summary>The viewer chose to see this tab as a picture.</summary>
    public volatile bool AsPicture;
    /// <summary>There is a page to go back or forward to.</summary>
    public volatile bool Back, Fwd;
    public volatile bool Loading;
    /// <summary>As the browser names it: "secure", "neutral", "insecure", "insecure-broken"… Empty until known.</summary>
    public volatile string Secure = "";
    /// <summary>The tab tells sites that it is a phone.</summary>
    public volatile bool Mobile;
    /// <summary>When that was last changed because of a page that opened, and the page was asked for again.</summary>
    public long SwitchedAt = -100_000;
    /// <summary>The tab whose link opened this one.</summary>
    public string? Opener;
    /// <summary>The size the page has now.</summary>
    public int W, H;
    /// <summary>The tab is at a page that nobody may show or touch (in the everyday browser). <see cref="Trips"/> counts these times.</summary>
    public volatile bool Away;
    public volatile int Trips;
}

/// <summary>
/// Watches one tab from the inside: a text field was tapped (the phone's keyboard opens), a list was tapped (the phone
/// shows it: the browser draws it in a window of its own, which is not in the picture), the page can be pulled down to
/// refresh. Also searches in the page. The script runs in a world of its own: the page doesn't see it, and it doesn't
/// see the page's scripts. Every frame gets one, frames of other sites too (each of those has a "session" of its own).
/// Without Runtime.enable: sites can tell by it that a program drives the browser.
/// </summary>
internal sealed class PageWatch
{
    private const string World = "btb";
    private readonly BrowserConn _tab;
    private readonly Action<JsonObject> _news;
    private readonly bool _shared;

    /// <summary>One frame's own world: the connection to it, and its number there.</summary>
    private sealed record Place(string? Session, int Context);

    private volatile Place? _main;
    /// <summary>Where the text field is that the keyboard is open for, and where the list is that the phone shows.</summary>
    private volatile Place? _editor, _list, _date;
    /// <summary>The viewer can answer when the page asks for a file or a date.</summary>
    private readonly bool _ask;

    /// <summary>A page that waits for files: the field in it, and the folder for what the viewer brings from elsewhere.</summary>
    private sealed record Asked(int Id, string? Session, int Node, bool Many, string Folder);
    private Asked? _files;
    /// <summary>One count for all the tabs: the answer finds the one that asked, also when another is shown by then.</summary>
    private static int _asked;
    private readonly List<string> _folders = new();

    /// <param name="news">Gets {"edit":…}, {"select":…}, {"pull":…}, {"file":…} or {"date":…}, as they go to the viewer.</param>
    /// <param name="shared">The tab is the user's own, and they may use it at the same time: what their mouse does is left alone.</param>
    /// <param name="ask">The viewer can answer when the page asks for a file or a date. Without it these stay as they were.</param>
    public PageWatch(BrowserConn tab, Action<JsonObject> news, bool shared = false, bool ask = false)
    {
        _shared = shared;
        _ask = ask;
        _tab = tab;
        _news = news;
    }

    public async Task StartAsync()
    {
        _tab.OnFrameEvent += OnEvent;
        _tab.Fire("Target.setAutoAttach", AttachToFrames());
        if (AsksForFiles) _tab.Fire("Page.setInterceptFileChooserDialog", new JsonObject { ["enabled"] = true });
        await Install(null, _tab.Frame).ConfigureAwait(false);
    }

    /// <summary>Not in the user's own tab: there the browser would stop opening its window for them too.</summary>
    private bool AsksForFiles => _ask && !_shared;

    private static JsonObject AttachToFrames() => new() { ["autoAttach"] = true, ["waitForDebuggerOnStart"] = false, ["flatten"] = true };

    /// <summary>News from the tab (<paramref name="session"/> is null), or from a frame of another site in it.</summary>
    public void OnEvent(string? session, string method, JsonObject p)
    {
        switch (method)
        {
            case "Page.frameNavigated":
            {
                if (p["frame"] is not JsonObject f || f["id"]?.GetValue<string>() is not { } id) return;
                // The page that had the text field is gone, and can't tell.
                if (session == null && f["parentId"] == null && _editor != null)
                {
                    _editor = null;
                    _news(new JsonObject { ["edit"] = "" });
                }
                _ = Install(session, id);
                break;
            }
            case "Target.attachedToTarget":
                if (p["targetInfo"]?["type"]?.GetValue<string>() == "iframe" && p["sessionId"]?.GetValue<string>() is { } s) _ = Enter(s);
                break;
            case "Page.javascriptDialogOpening" when session != null:
                // As in the page itself: accepted, or everything stays stuck where nobody can answer.
                _ = Accept(session);
                break;
            case "Page.fileChooserOpened" when AsksForFiles:
                // Without a field (a script that asks the browser itself) there is no way to answer, and the page sees it as cancelled.
                if (p["backendNodeId"]?.GetValue<int>() is { } node) _ = AskForFiles(session, node, p["mode"]?.GetValue<string>() == "selectMultiple");
                break;
            case "Runtime.bindingCalled":
                if (p["name"]?.GetValue<string>() != World || p["executionContextId"]?.GetValue<int>() is not { } context) return;
                if (JsonNode.Parse(p["payload"]?.GetValue<string>() ?? "") is JsonObject o) Said(new Place(session, context), o);
                break;
        }
    }

    private void Said(Place from, JsonObject o)
    {
        if (o["edit"]?.GetValue<string>() is { } kind)
        {
            if (kind.Length > 0) _editor = from;
            // A frame that lost the focus says so at its own pace, sometimes after the next field already has it.
            else if (from != _editor && from != _main) return;
            else _editor = null;
        }
        if (o["select"] != null) _list = from;
        if (o["date"] != null) _date = from;
        _news(o);
    }

    private async Task Enter(string session)
    {
        try
        {
            await _tab.Call("Page.enable", null, session).ConfigureAwait(false);
            await _tab.Call("Target.setAutoAttach", AttachToFrames(), session).ConfigureAwait(false);
            var tree = await _tab.Call("Page.getFrameTree", null, session).ConfigureAwait(false);
            if (tree["frameTree"]?["frame"]?["id"]?.GetValue<string>() is { } id) await Install(session, id).ConfigureAwait(false);
            if (AsksForFiles) await _tab.Call("Page.setInterceptFileChooserDialog", new JsonObject { ["enabled"] = true }, session).ConfigureAwait(false);
        }
        catch { } // the frame is already gone
    }

    private async Task Accept(string session)
    {
        try { await _tab.Call("Page.handleJavaScriptDialog", new JsonObject { ["accept"] = true }, session).ConfigureAwait(false); }
        catch { } // already answered through the page
    }

    private async Task Install(string? session, string frame)
    {
        try
        {
            var r = await _tab.Call("Page.createIsolatedWorld", new JsonObject { ["frameId"] = frame, ["worldName"] = World }, session).ConfigureAwait(false);
            int context = r["executionContextId"]!.GetValue<int>();
            if (session == null && frame == _tab.Frame) _main = new Place(null, context);
            await _tab.Call("Runtime.addBinding", new JsonObject { ["name"] = World, ["executionContextId"] = context }, session).ConfigureAwait(false);
            lock (_places) _places.Add(new Place(session, context));
            await Run(new Place(session, context), (_shared ? "window.btbShared=1;" : "") + (_ask ? "window.btbAsk=1;" : "") + Script).ConfigureAwait(false);
        }
        catch { } // the frame went on to another page meanwhile, and that one gets its own
    }

    private async Task<string> Run(Place at, string expr)
    {
        var r = await _tab.Call("Runtime.evaluate", new JsonObject
        {
            ["expression"] = expr, ["contextId"] = at.Context, ["returnByValue"] = true,
        }, at.Session).ConfigureAwait(false);
        return r["result"]?["value"]?.ToString() ?? "";
    }

    /// <summary>Everywhere the script runs. Some of these are gone.</summary>
    private readonly HashSet<Place> _places = new();

    /// <summary>
    /// The page stays open for the user, without a viewer: the script lets go of it. Otherwise lists in it wouldn't open on the computer.
    /// </summary>
    public void Release()
    {
        Place[] all;
        lock (_places) { all = _places.ToArray(); _places.Clear(); }
        foreach (var at in all)
            _ = Run(at, "window.btbFind&&btbFind('',0);window.btbOff=1").ContinueWith(t => t.Exception, TaskContinuationOptions.OnlyOnFaulted);
    }

    /// <summary>Nobody sees the page for now: a film or a song in it stops, also in its frames, and doesn't go on by itself afterwards.</summary>
    public void Quiet()
    {
        Place[] all;
        lock (_places) all = _places.ToArray();
        foreach (var at in all)
            _ = Run(at, "document.querySelectorAll('video,audio').forEach(e=>{if(!e.paused)e.pause()})").ContinueWith(t => t.Exception, TaskContinuationOptions.OnlyOnFaulted);
    }

    /// <summary>
    /// Marks <paramref name="text"/> in the page and goes to the first place from what is shown, or
    /// <paramref name="step"/> places on. Returns {n: how many, i: which one is shown, more: there are more than n}.
    /// An empty text removes the marks.
    /// </summary>
    public async Task<JsonObject?> Find(string text, int step)
    {
        for (int i = 0; ; i++)
            try
            {
                if (_main is not { } at) throw new IOException("no page");
                return JsonNode.Parse(await Run(at, $"btbFind({JsonSerializer.Serialize(text)},{step})").ConfigureAwait(false)) as JsonObject;
            }
            catch (Exception ex) when (i == 0 && ex is IOException or JsonException)
            {
                // Not there yet (the page has just opened).
                await Install(null, _tab.Frame).ConfigureAwait(false);
            }
    }

    /// <summary>The viewer chose this line of the list it was shown.</summary>
    public async Task Pick(int index)
    {
        if (_list is not { } at) return;
        _list = null;
        await Run(at, $"btbPick({index})").ConfigureAwait(false);
    }

    /// <summary>The viewer chose this date or time ("" clears it), in the way the field itself writes it.</summary>
    public async Task SetDate(string value)
    {
        if (_date is not { } at) return;
        _date = null;
        await Run(at, $"btbDate({JsonSerializer.Serialize(value)})").ConfigureAwait(false);
    }

    // ---------------------------------------------------------------- files that the page asks for

    private async Task AskForFiles(string? session, int node, bool many)
    {
        try
        {
            var r = await _tab.Call("DOM.describeNode", new JsonObject { ["backendNodeId"] = node }, session).ConfigureAwait(false);
            // Name, value, name, value…
            var attrs = (r["node"]?["attributes"] as JsonArray)?.Select(x => x?.GetValue<string>() ?? "").ToList() ?? new();
            string? Attr(string name) { for (int i = 0; i + 1 < attrs.Count; i += 2) if (attrs[i] == name) return attrs[i + 1]; return null; }
            var folder = TempFiles.NewDir("לאתר");
            Asked asked;
            lock (_folders)
            {
                _folders.Add(folder);
                _files = asked = new Asked(Interlocked.Increment(ref _asked), session, node, many, folder);
            }
            var accept = Attr("accept") ?? "";
            var o = new JsonObject { ["id"] = asked.Id, ["many"] = many, ["accept"] = accept.Length > 500 ? "" : accept, ["to"] = folder };
            if (Attr("webkitdirectory") != null) o["dir"] = true;
            _news(new JsonObject { ["file"] = o });
        }
        catch (Exception ex) { Log.Write("browser file: " + ex.Message); }
    }

    /// <summary>The viewer's answer: files on this computer (it put its own in the folder it was told). None: it gave up.</summary>
    public async Task GiveFiles(int id, IReadOnlyList<string> files)
    {
        Asked? f;
        lock (_folders)
        {
            f = _files;
            if (f == null || f.Id != id) return;
            _files = null;
        }
        try
        {
            var there = files.Where(File.Exists).Take(f.Many ? 500 : 1).ToList();
            if (there.Count > 0)
            {
                await _tab.Call("DOM.setFileInputFiles", new JsonObject
                {
                    ["files"] = new JsonArray(there.Select(x => (JsonNode)x).ToArray()), ["backendNodeId"] = f.Node,
                }, f.Session).ConfigureAwait(false);
                return;
            }
            // As a browser tells the page when its window is closed. Some pages wait for that.
            var r = await _tab.Call("DOM.resolveNode", new JsonObject { ["backendNodeId"] = f.Node }, f.Session).ConfigureAwait(false);
            await _tab.Call("Runtime.callFunctionOn", new JsonObject
            {
                ["objectId"] = r["object"]!["objectId"]!.GetValue<string>(),
                ["functionDeclaration"] = "function(){this.dispatchEvent(new Event('cancel',{bubbles:true}))}",
            }, f.Session).ConfigureAwait(false);
            if (files.Count > 0) throw new IOException("the files are not there");
        }
        catch (Exception ex)
        {
            Log.Write("browser file: " + ex.Message);
            // The page went on meanwhile, or the browser refused.
            if (files.Count > 0) _news(new JsonObject { ["file"] = new JsonObject { ["id"] = id, ["err"] = true } });
        }
    }

    /// <summary>The tab is closed, and nobody reads these files any more. (What is left after a crash goes with the other temporary files.)</summary>
    public void DropFiles()
    {
        string[] all;
        lock (_folders) { all = _folders.ToArray(); _folders.Clear(); }
        foreach (var d in all)
            try { Directory.Delete(d, true); } catch (Exception ex) { Log.Write("browser file: " + ex.Message); }
    }

    /// <summary>
    /// "edit": the kind of text field that was tapped (or got the focus because of a tap), or "" when it lost the focus.
    /// A page that takes the focus by itself, while opening, says nothing: the keyboard shouldn't jump up.
    /// "pull": the finger that came down now can pull the page to refresh: nothing under it can scroll up, and the page
    /// doesn't use the movement for something of its own (a map, a drawing). Taken back when it turns out otherwise.
    /// </summary>
    private const string Script = """
        (()=>{
        window.btbOff=0;if(window.btbOn)return;window.btbOn=1;
        const say=o=>{try{btb(JSON.stringify(o))}catch(e){}};
        const now=()=>performance.now();
        const active=()=>{let e=document.activeElement;while(e&&e.shadowRoot&&e.shadowRoot.activeElement)e=e.shadowRoot.activeElement;return e};
        const kind=e=>{
          if(!e||e.readOnly||e.disabled)return'';
          const t=e.tagName,m=(e.inputMode||'').toLowerCase();
          const area=t==='TEXTAREA'||e.isContentEditable;
          if(!area&&!(t==='INPUT'&&/^(text|search|url|tel|email|password|number)$/.test(e.type)))return'';
          if(m==='none')return'';
          if(e.type==='password')return'password';
          if(/^(numeric|decimal)$/.test(m))return'number';
          if(/^(tel|email|url|search)$/.test(m))return m;
          return area?'area':e.type};
        let tap=-1e9,timer=0;
        const tell=()=>{
          const e=active();
          if(e&&/^I?FRAME$/.test(e.tagName))return;
          const k=document.hasFocus()?kind(e):'';
          if(!k)say({edit:''});else if(now()-tap<3000)say({edit:k})};
        const later=()=>{clearTimeout(timer);timer=setTimeout(tell,30)};
        addEventListener('pointerdown',e=>{if(e.isTrusted)tap=now()},true);
        addEventListener('click',e=>{if(e.isTrusted&&kind(active())&&e.composedPath().includes(active()))later()},true);
        let sel=null;
        let by='';addEventListener('pointerdown',e=>{by=e.pointerType},true);
        const list=e=>{const s=e.composedPath()[0];return !window.btbOff&&!(window.btbShared&&by!=='touch')&&e.isTrusted&&s instanceof HTMLSelectElement&&!s.disabled&&!s.multiple&&s.size<2?s:null};
        addEventListener('mousedown',e=>{const s=list(e);if(s){e.preventDefault();s.focus({preventScroll:true})}},true);
        addEventListener('click',e=>{
          const s=list(e);if(!s)return;
          sel=s;
          say({select:{i:s.selectedIndex,items:[...s.options].slice(0,500).map(o=>({t:(o.label||o.text).trim().slice(0,120),
            off:o.disabled||!!(o.parentElement&&o.parentElement.tagName==='OPTGROUP'&&o.parentElement.disabled),hide:o.hidden||undefined}))}})},true);
        window.btbPick=i=>{
          const s=sel;sel=null;
          if(!s||!s.isConnected||!s.options[i]||s.selectedIndex===i)return;
          s.selectedIndex=i;
          s.dispatchEvent(new Event('input',{bubbles:true,composed:true}));s.dispatchEvent(new Event('change',{bubbles:true}))};
        let dat=null;
        const date=e=>{const s=e.composedPath()[0];return window.btbAsk&&!window.btbOff&&!(window.btbShared&&by!=='touch')&&e.isTrusted&&s instanceof HTMLInputElement&&!s.disabled&&!s.readOnly&&/^(date|time|datetime-local|month|week)$/.test(s.type)?s:null};
        addEventListener('mousedown',e=>{const s=date(e);if(s){e.preventDefault();s.focus({preventScroll:true})}},true);
        addEventListener('click',e=>{
          const s=date(e);if(!s)return;
          e.preventDefault();dat=s;
          say({date:{k:s.type,v:s.value,min:s.min,max:s.max,need:s.required}})},true);
        window.btbDate=v=>{
          const s=dat;dat=null;
          if(!s||!s.isConnected||s.value===v)return;
          s.value=v;
          s.dispatchEvent(new Event('input',{bubbles:true,composed:true}));s.dispatchEvent(new Event('change',{bubbles:true}))};
        addEventListener('focusin',later,true);
        addEventListener('focusout',later,true);
        if(window!==top)return;
        addEventListener('resize',()=>{const e=active();if(kind(e))setTimeout(()=>e.scrollIntoViewIfNeeded(true),50)});
        let pull=0;
        const drop=()=>{if(pull){pull=0;say({pull:false})}};
        const up=e=>{
          const c=getComputedStyle(e),root=e===document.scrollingElement;
          if(!/^(auto|manipulation)$|pan-y|pan-down/.test(c.touchAction))return true;
          if((root||e===document.body)&&c.overscrollBehaviorY!=='auto')return true;
          if(!root&&!/auto|scroll/.test(c.overflowY))return false;
          if(e.scrollHeight<=e.clientHeight+1)return false;
          if(c.overscrollBehaviorY!=='auto')return true;
          return c.flexDirection==='column-reverse'&&c.display.includes('flex')?e.scrollTop>e.clientHeight-e.scrollHeight+1:e.scrollTop>0};
        addEventListener('touchstart',e=>{
          pull=0;
          if(e.touches.length!==1)return;
          if(e.composedPath().some(x=>x instanceof Element&&up(x)))return;
          pull=1;say({pull:true})},{capture:true,passive:true});
        addEventListener('touchmove',e=>{if(e.defaultPrevented)drop()},{passive:true});
        addEventListener('scroll',drop,{capture:true,passive:true});
        let F=null;
        const clear=()=>{F=null;CSS.highlights.delete('btb-find');CSS.highlights.delete('btb-now')};
        const scan=q=>{
          const esc=[...q].map(c=>/\s/.test(c)?' ':c.replace(/[\\^$.*+?()[\]{}|\/-]/,'\\$&')+'[\\u0591-\\u05bd\\u05bf\\u05c1\\u05c2\\u05c4\\u05c5\\u05c7]*').join('').replace(/ +/g,'\\s+');
          const re=new RegExp(esc,'giu'),nodes=[],starts=[],seen=new Map();let parts=[],len=0,last=null;
          const add=s=>{parts.push(s);len+=s.length};
          const w=document.createTreeWalker(document.body||document.documentElement,NodeFilter.SHOW_TEXT);
          for(let n;n=w.nextNode();){
            const p=n.parentElement;if(!p)continue;
            let b=seen.get(p);
            if(b===undefined){
              b=null;
              if(!/^(SCRIPT|STYLE|NOSCRIPT|TEMPLATE|TEXTAREA|SELECT|OPTION)$/.test(p.tagName)&&p.checkVisibility({checkVisibilityCSS:true}))
                for(b=p;b.parentElement&&/^(inline|contents)/.test(getComputedStyle(b).display);)b=b.parentElement;
              seen.set(p,b)}
            if(!b)continue;
            if(b!==last||(n.previousSibling&&n.previousSibling.nodeName==='BR')){add('\0');last=b}
            nodes.push(n);starts.push(len);add(n.data)}
          const text=parts.join(''),all=[];let at=0,more=false;
          for(let m;m=re.exec(text);){
            if(all.length===1000){more=true;break}
            const a=m.index,z=a+m[0].length,r=document.createRange();
            while(at+1<nodes.length&&starts[at+1]<=a)at++;
            let e=at;while(e+1<nodes.length&&starts[e+1]<z)e++;
            r.setStart(nodes[at],a-starts[at]);r.setEnd(nodes[e],z-starts[e]);all.push(r)}
          return{q,all,more,i:-1}};
        const show=r=>{
          for(let e=r.startContainer.parentElement;e;e=e.parentElement){
            const root=e===document.scrollingElement;
            if(!root&&!(e.scrollHeight>e.clientHeight+1&&/auto|scroll/.test(getComputedStyle(e).overflowY)))continue;
            const b=r.getBoundingClientRect(),t=root?0:e.getBoundingClientRect().top,h=root?innerHeight:e.clientHeight;
            if(b.top<t+h*.15||b.bottom>t+h*.85)e.scrollTo({top:e.scrollTop+b.top-t-h/2,behavior:'instant'})}};
        window.btbFind=(q,step)=>{
          if(!q.trim()){clear();return JSON.stringify({n:0,i:0})}
          let f=F;
          if(!f||f.q!==q||f.all.some(r=>!r.startContainer.isConnected))f=F=scan(q);
          if(!f.all.length){clear();return JSON.stringify({n:0,i:0})}
          if(f.i<0){f.i=f.all.findIndex(r=>r.getBoundingClientRect().bottom>0);if(f.i<0)f.i=0}
          else f.i=(f.i+step+f.all.length)%f.all.length;
          if(!window.btbSheet){window.btbSheet=new CSSStyleSheet();btbSheet.replaceSync('::highlight(btb-find){background-color:#ffeb3b;color:#000}::highlight(btb-now){background-color:#ff9800;color:#000}')}
          if(!document.adoptedStyleSheets.includes(btbSheet))document.adoptedStyleSheets=[...document.adoptedStyleSheets,btbSheet];
          CSS.highlights.set('btb-find',new Highlight(...f.all));
          const h=new Highlight(f.all[f.i]);h.priority=1;CSS.highlights.set('btb-now',h);
          show(f.all[f.i]);
          return JSON.stringify({n:f.all.length,i:f.i+1,more:f.more})};
        })()
        """;
}
