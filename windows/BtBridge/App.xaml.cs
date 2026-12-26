using System.Windows;
using BtBridge.Core;
using Forms = System.Windows.Forms;

namespace BtBridge;

public partial class App : Application
{
    private const string InstanceName = "BtBridge-SingleInstance-7f3c2a10";
    private Mutex? _mutex;
    private EventWaitHandle? _showSignal;
    private Forms.NotifyIcon? _tray;
    private MainWindow? _main;
    private ClipboardWatcher? _clipboard;

    public static Bridge Core { get; private set; } = null!;
    public bool Exiting { get; private set; }

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        _mutex = new Mutex(true, InstanceName, out bool first);
        var sendFiles = ShellSend.FilesIn(e.Args);
        if (!first)
        {
            // Already running: "Send to" hands it the files; otherwise ask it to show its window.
            if (sendFiles is { Length: > 0 } && ShellSend.TryHandOver(sendFiles)) { Shutdown(); return; }
            try { EventWaitHandle.OpenExisting(InstanceName + "-show").Set(); } catch { }
            Shutdown();
            return;
        }
        _showSignal = new EventWaitHandle(false, EventResetMode.AutoReset, InstanceName + "-show");
        new Thread(() =>
        {
            while (_showSignal.WaitOne())
                try { Dispatcher.Invoke(ShowMain); } catch (Exception ex) { Log.Write("show: " + ex.Message); }
        }) { IsBackground = true }.Start();

        AppDomain.CurrentDomain.UnhandledException += (_, ex) => Log.Write("CRASH: " + ex.ExceptionObject);
        DispatcherUnhandledException += (_, ex) =>
        {
            Log.Write("UI error: " + ex.Exception);
            MessageBox.Show(Heb.Of(ex.Exception), "גשר בלוטוס", MessageBoxButton.OK, MessageBoxImage.Error);
            ex.Handled = true;
        };

        Core = new Bridge();
        Look.Start(Core.Settings.Theme);
        // The whole name: "Startup" alone is an event of Application here.
        Core.StartsWithWindows = (() => global::BtBridge.Startup.Enabled, on => global::BtBridge.Startup.Enabled = on);
        // From the settings window, or from a phone (then on a worker thread).
        Core.SettingsApplied += were => Dispatcher.BeginInvoke(() =>
        {
            Look.Apply(Core.Settings.Theme);
            if (were.SendToMenu != Core.Settings.SendToMenu) ShellSend.Sync(Core.Settings.SendToMenu);
        });
        if (!Core.Settings.HasPassword)
        {
            var dlg = new SetPasswordWindow(firstRun: true);
            if (dlg.ShowDialog() != true) { Shutdown(); return; }
            // Just installed: everything is new, and nothing changed.
            Core.News.Seen(AppInfo.Version);
        }
        if (Identity.WasReset)
            MessageBox.Show("המפתח של המחשב לא נטען, ולכן נוצר מפתח חדש.\nהמכשירים המוכרים יבקשו את הסיסמה פעם אחת.",
                "גשר בלוטוס", MessageBoxButton.OK, MessageBoxImage.Warning, MessageBoxResult.OK,
                MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign);
        Core.Start();
        Core.Shared.Start();
        Core.News.Start();
        try { _clipboard = new ClipboardWatcher(Core); }
        catch (Exception ex) { Log.Write("clipboard watcher: " + ex.Message); }

        _tray = new Forms.NotifyIcon
        {
            Icon = AppIcon.Tray(),
            Text = "גשר בלוטוס",
            Visible = true,
            ContextMenuStrip = new Forms.ContextMenuStrip { RightToLeft = Forms.RightToLeft.Yes },
        };
        _tray.ContextMenuStrip.Items.Add("פתח", null, (_, _) => ShowMain());
        // Only while a phone controls something here: there is no mark on the screen, so this is the way to stop it.
        var stopControl = _tray.ContextMenuStrip.Items.Add("עצור את השליטה במחשב", null, (_, _) => ScreenSource.StopAll());
        _tray.ContextMenuStrip.Opening += (_, _) => stopControl.Visible = ScreenSource.Count > 0 || KeptBrowsers.Any;
        _tray.ContextMenuStrip.Items.Add("יציאה", null, (_, _) => ExitApp());
        _tray.DoubleClick += (_, _) => ShowMain();
        Core.Notice += (kind, msg) => Dispatcher.BeginInvoke(() => Balloon(kind, msg));
        // The phone's notifications, next to the clock.
        Core.PhoneNotification += n => Dispatcher.BeginInvoke(() =>
        {
            // Whether these are shown was already decided, by the settings here and by the app that sent it (Bridge.OnEvent).
            Balloon(NoticeKind.Always, string.IsNullOrWhiteSpace(n.Text) ? n.Title : (string.IsNullOrWhiteSpace(n.Title) ? n.Text : n.Title + "\n" + n.Text),
                $"{Core.DisplayName(n.S)} · {n.App}");
            _noteBalloon = true;
            _notes?.Refresh();
        });
        // A click on a phone notification opens the list, to answer or open it; any other message opens the main window.
        _tray.BalloonTipClicked += (_, _) => { if (_noteBalloon) ShowNotes(); else { bool news = _newsBalloon; ShowMain(); if (news) ShowUpdate(); } };
        Core.News.Found += r => Dispatcher.BeginInvoke(() =>
        {
            Balloon(NoticeKind.Updates, $"יצאה גרסה {r.Version}. לחץ כאן כדי לראות מה חדש ולהוריד.");
            _newsBalloon = true;
        });

        // The extension in the user's everyday browser, if they have it.
        Task.Run(EverydayBrowser.Resume);

        // "Send to → גשר בלוטוס" from File Explorer.
        ShellSend.Sync(Core.Settings.SendToMenu);
        ShellSend.Listen(files => Dispatcher.BeginInvoke(() => SendFromShell(files)));

        // Started with Windows: stay next to the clock.
        if (e.Args.Contains("--tray")) _main = new MainWindow();
        else if (sendFiles is { Length: > 0 }) { _main = new MainWindow(); SendFromShell(sendFiles); }
        else ShowMain();
    }

    private void SendFromShell(string[] files)
    {
        _main ??= new MainWindow();
        _ = _main.SendFromShell(files);
    }

    private bool _noteBalloon, _newsBalloon;
    private NotesWindow? _notes;

    /// <summary>The phone's notifications, with "answer", "open on the phone" and "close".</summary>
    public void ShowNotes()
    {
        if (_notes == null)
        {
            _notes = new NotesWindow();
            _notes.Closed += (_, _) => _notes = null;
        }
        _notes.Show();
        _notes.Activate();
    }

    /// <summary>A message next to the clock, if the user wants messages of this kind.</summary>
    public void Balloon(NoticeKind kind, string msg, string title = "גשר בלוטוס")
    {
        if (_tray == null || msg.Length == 0 || !Core.Settings.Shows(kind)) return;
        _noteBalloon = _newsBalloon = false;
        _tray.BalloonTipTitle = title.Length > 60 ? title[..60] : title;
        _tray.BalloonTipText = msg.Length > 250 ? msg[..250] + "…" : msg;
        _tray.ShowBalloonTip(3000);
    }

    public void ShowMain()
    {
        _main ??= new MainWindow();
        _main.Show();
        if (_main.WindowState == WindowState.Minimized) _main.WindowState = WindowState.Normal;
        _main.Activate();
        // The first time after an update, unless it was already seen on the phone.
        if (Core.News.Unseen() is { Count: > 0 } news)
        {
            Core.SawNews();
            NewsWindow.WhatsNew(news).ShowOver(_main);
        }
    }

    /// <summary>A newer version is out: what is new in it, and where to download it.</summary>
    private void ShowUpdate()
    {
        if (Core.News.Newer is { Count: > 0 } newer) NewsWindow.Update(newer).ShowOver(_main!);
    }

    public void ExitApp()
    {
        Exiting = true;
        if (_tray != null) _tray.Visible = false;
        _tray?.Dispose();
        try { Task.WaitAll(Core.Sessions.Select(s => Task.Run(() => s.Leave("exit"))).ToArray(), 3000); }
        catch (Exception ex) { Log.Write("exit: " + ex.Message); }
        _main?.SaveTransfersNow();
        // The separate browser writes its logins as it closes: give it the time before this program ends.
        _main?.Hide();
        BrowserHost.CloseAll(TimeSpan.FromSeconds(12));
        Shutdown();
    }
}
