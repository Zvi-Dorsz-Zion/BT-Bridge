using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using BtBridge.Core;

namespace BtBridge;

/// <summary>Small dialogs built in code: a common frame with a body and OK/Cancel.</summary>
public class DialogBase : Window
{
    protected readonly StackPanel Body = new() { Margin = new Thickness(20, 16, 20, 8) };
    protected readonly TextBlock Error = new TextBlock { TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 6, 0, 0), Visibility = Visibility.Collapsed }.Ink("Danger");
    protected readonly Button OkButton;
    private readonly DockPanel _root = new();
    private readonly StackPanel _foot = new();

    protected DialogBase(string title, string okText = "אישור")
    {
        Title = title;
        FlowDirection = FlowDirection.RightToLeft;
        FontFamily = new FontFamily("Segoe UI");
        FontSize = 14;
        SizeToContent = SizeToContent.WidthAndHeight;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Icon = AppIcon.Window();
        MinWidth = 380;
        MaxWidth = 520;

        OkButton = new Button { Content = okText, IsDefault = true, Style = (Style)Application.Current.Resources["Primary"], MinWidth = 90 };
        OkButton.Click += (_, _) => { if (Validate()) DialogResult = true; };
        var cancel = new Button { Content = "ביטול", IsCancel = true, MinWidth = 90 };
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(16, 6, 16, 14) };
        buttons.Children.Add(OkButton);
        buttons.Children.Add(cancel);
        _foot.Children.Add(buttons);

        // The buttons always show; what is above them scrolls when the screen is too short for it.
        DockPanel.SetDock(_foot, Dock.Bottom);
        _root.Children.Add(_foot);
        _root.Children.Add(Look.Scroll(Body));
        Content = _root;
        Look.Dress(this);
        Loaded += (_, _) => FocusFirst();
    }

    /// <summary>Another content instead of <see cref="Body"/>, with the error message under it, next to the buttons.</summary>
    protected void Fill(UIElement content)
    {
        _root.Children.RemoveAt(1);
        _root.Children.Add(content);
        Error.Margin = new Thickness(20, 8, 20, 0);
        _foot.Children.Insert(0, Error);
    }

    protected virtual bool Validate() => true;
    protected virtual void FocusFirst() { }

    protected void ShowError(string msg)
    {
        Error.Text = msg;
        Error.Visibility = Visibility.Visible;
    }

    protected static TextBlock Text(string s, bool bold = false, double top = 0) => new()
    {
        Text = s,
        TextWrapping = TextWrapping.Wrap,
        FontWeight = bold ? FontWeights.SemiBold : FontWeights.Normal,
        Margin = new Thickness(0, top, 0, 4),
    };
}

/// <summary>Asks for the other device's password (first connection).</summary>
/// <summary>"Send to" with more than one device connected: which one gets the files.</summary>
public sealed class ChooseDeviceWindow : DialogBase
{
    private readonly ListBox _list = new() { MinHeight = 80, Margin = new Thickness(0, 8, 0, 0) };
    public Session? Chosen => (_list.SelectedItem as ListBoxItem)?.Tag as Session;

    public ChooseDeviceWindow(IEnumerable<Session> sessions, int files) : base("שליחה בגשר בלוטוס", "שלח")
    {
        Body.Children.Add(Text(files == 1 ? "לאיזה מכשיר לשלוח את הקובץ?" : $"לאיזה מכשיר לשלוח את {files} הפריטים?", bold: true));
        foreach (var s in sessions) _list.Items.Add(new ListBoxItem { Content = App.Core.DisplayName(s), Tag = s });
        _list.SelectedIndex = 0;
        _list.MouseDoubleClick += (_, _) => { if (Chosen != null) DialogResult = true; };
        Body.Children.Add(_list);
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        Topmost = true;
    }

    protected override void FocusFirst() => _list.Focus();
}

public sealed class PasswordWindow : DialogBase
{
    private readonly PasswordBox _pw = new();
    private readonly CheckBox _remember = new() { Content = "אל תבקש שוב סיסמה ממכשיר זה", IsChecked = true, Margin = new Thickness(0, 10, 0, 0) };

    public PasswordAnswer? Answer { get; private set; }

    public PasswordWindow(string peerName, bool wrongBefore) : base("סיסמה", "התחבר")
    {
        Body.Children.Add(Text($"הזן את הסיסמה של \"{peerName}\"", bold: true));
        Body.Children.Add(Text("זו הסיסמה שנקבעה במכשיר השני, בהגדרות של גשר בלוטוס."));
        Body.Children.Add(_pw);
        Body.Children.Add(_remember);
        Body.Children.Add(Error);
        if (wrongBefore) ShowError("הסיסמה שגויה. נסה שוב.");
    }

    protected override void FocusFirst() => _pw.Focus();

    protected override bool Validate()
    {
        if (_pw.Password.Length == 0) { ShowError("הזן סיסמה"); return false; }
        Answer = new PasswordAnswer(_pw.Password, _remember.IsChecked == true);
        return true;
    }
}

/// <summary>Sets this computer's password (first run, or from settings).</summary>
public sealed class SetPasswordWindow : DialogBase
{
    private readonly PasswordBox _a = new(), _b = new();

    public SetPasswordWindow(bool firstRun) : base(firstRun ? "ברוך הבא לגשר בלוטוס" : "שינוי סיסמה", "שמור")
    {
        if (firstRun)
        {
            Body.Children.Add(Text("קבע סיסמה למחשב הזה", bold: true));
            Body.Children.Add(Text("מכשיר שמתחבר למחשב בפעם הראשונה יצטרך להזין אותה. אם תסמן שם \"אל תבקש שוב\", הוא לא יצטרך להזין אותה שוב."));
        }
        Body.Children.Add(Text("סיסמה (לפחות 4 תווים)", top: 6));
        Body.Children.Add(_a);
        Body.Children.Add(Text("שוב, לאימות", top: 6));
        Body.Children.Add(_b);
        Body.Children.Add(Error);
    }

    protected override void FocusFirst() => _a.Focus();

    protected override bool Validate()
    {
        if (_a.Password.Length < 4) { ShowError("הסיסמה קצרה מדי"); return false; }
        if (_a.Password != _b.Password) { ShowError("הסיסמאות לא זהות"); return false; }
        App.Core.Settings.SetPassword(_a.Password);
        return true;
    }
}

/// <summary>One line of text (new folder, rename).</summary>
public sealed class InputWindow : DialogBase
{
    private readonly TextBox _box = new();
    private readonly bool _allowEmpty;
    public string Value => _box.Text.Trim();

    public InputWindow(string title, string prompt, string initial = "", bool allowEmpty = false) : base(title)
    {
        _allowEmpty = allowEmpty;
        Body.Children.Add(Text(prompt));
        _box.Text = initial;
        Body.Children.Add(_box);
        Body.Children.Add(Error);
    }

    protected override void FocusFirst()
    {
        _box.Focus();
        var dot = _box.Text.LastIndexOf('.');
        _box.Select(0, dot > 0 ? dot : _box.Text.Length);
    }

    protected override bool Validate()
    {
        if (Value.Length == 0) { if (_allowEmpty) return true; ShowError("הזן שם"); return false; }
        if (Value.IndexOfAny(new[] { '\\', '/', ':', '*', '?', '"', '<', '>', '|' }) >= 0) { ShowError("השם מכיל תו אסור"); return false; }
        return true;
    }
}

/// <summary>The settings, by subject: the subjects on the side, and the chosen one next to them. "Save" keeps all of them.</summary>
public sealed class SettingsWindow : DialogBase
{
    private readonly TextBox _name = new();
    private readonly TextBox _dir = new() { FlowDirection = FlowDirection.LeftToRight };
    private readonly ComboBox _cleanup = new() { MinWidth = 120, HorizontalAlignment = HorizontalAlignment.Left };
    private static readonly (int Hours, string Label)[] CleanupChoices =
        { (1, "שעה"), (6, "6 שעות"), (24, "יום"), (24 * 7, "שבוע") };
    private readonly ComboBox _look = new() { MinWidth = 160, HorizontalAlignment = HorizontalAlignment.Left };
    private static readonly (string Value, string Label)[] LookChoices =
        { ("auto", "כמו בווינדוס"), ("light", "בהיר"), ("dark", "כהה") };
    private readonly CheckBox _tray = Check("כשסוגרים את החלון, להמשיך לפעול ליד השעון");
    private readonly CheckBox _startup = Check("להפעיל יחד עם המחשב (מוסתר ליד השעון)");
    private readonly CheckBox _reconnect = Check("להתחבר לבד למכשירים מוכרים כשהם בטווח");
    private readonly CheckBox _wifiOnly = Check("וויפי בלבד: לא להשתמש בבלוטוס");
    private readonly CheckBox _control = Check("לאפשר למכשירים מוכרים לצפות במסך המחשב, לשלוט בו ולפתוח בו קבצים");
    private readonly CheckBox _direct = Check("רשת ישירה, כשאין רשת משותפת");
    private readonly CheckBox _clip = Check("לוח הדבקה משותף");
    private readonly CheckBox _notif = Check("התראות שמופיעות בטלפון");
    /// <summary>The kinds of messages that can be turned off.</summary>
    private static readonly (NoticeKind Kind, string Label, string Detail)[] NoticeChoices =
    {
        (NoticeKind.Connection, "חיבור", "כשמכשיר התחבר למחשב."),
        (NoticeKind.Control, "שליטה במחשב", "כשהטלפון מתחיל לצפות במסך או לשלוט בתוכנה. גם בלי ההודעה, אפשר לעצור מהתפריט של הסמל ליד השעון."),
        (NoticeKind.Files, "קבצים", "קבצים שהתקבלו, נשלחים או הועתקו."),
        (NoticeKind.Updates, "עדכונים", "כשיוצאת גרסה חדשה של גשר בלוטוס, וכשהעדכון של הטלפון נשלח. כשזה כבוי, גם לא נבדק אם יצאה גרסה."),
        (NoticeKind.Tips, "טיפים והסברים", "למשל איך להעביר קבצים בכבל, או שהתוכנה ממשיכה לפעול ליד השעון."),
    };
    private readonly Dictionary<NoticeKind, CheckBox> _notices = new();
    private readonly CheckBox _sendTo = Check("\"גשר בלוטוס\" בתפריט \"שלח אל\" של ווינדוס");
    private readonly ComboBox _siteList = new() { MinWidth = 220, HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 8, 0, 0) };
    private static readonly (string Value, string Label)[] SiteListChoices =
        { ("auto", "להתעדכן לבד, פעם ביום"), ("manual", "להתעדכן רק כשלוחצים כאן"), ("off", "לא להשתמש ברשימה") };
    private readonly ListBox _trusted = new() { Height = 150, DisplayMemberPath = "Label" };

    private readonly ListBox _pages = new() { Width = 170, BorderThickness = new Thickness(0), Padding = new Thickness(8) };
    private readonly ContentControl _page = new() { Focusable = false };

    private sealed record TrustedRow(string Fp, string Label);

    private static CheckBox Check(string text) => new() { Content = text, Margin = new Thickness(0, 12, 0, 0) };

    public SettingsWindow() : base("הגדרות", "שמור")
    {
        SizeToContent = SizeToContent.Manual;
        ResizeMode = ResizeMode.CanResize;
        MaxWidth = double.PositiveInfinity;
        Width = 720;
        MinWidth = 560;
        MinHeight = 380;
        Height = Math.Min(600, MaxHeight);

        _pages.SetResourceReference(BackgroundProperty, "Surface");
        Page("כללי", "\uE713", General());
        Page("חיבור", "\uE702", Connection());
        Page("פרטיות ושליטה", "\uE72E", Privacy());
        Page("הודעות", "\uEA8F", Notices());
        Page("דפדפן", "\uE774", Browser());
        Page("מכשירים מוכרים", "\uE8EA", Devices());
        Page("אודות", "\uE946", About());
        _pages.SelectionChanged += (_, _) => _page.Content = (_pages.SelectedItem as ListBoxItem)?.Tag;
        _pages.SelectedIndex = 0;

        // The subjects stay in their place, and only the chosen one scrolls.
        var root = new DockPanel();
        DockPanel.SetDock(_pages, Dock.Left);
        root.Children.Add(_pages);
        root.Children.Add(_page);
        Body.Children.Clear();
        Fill(root);
        LoadTrusted();
    }

    /// <summary>The first subject, where typing begins.</summary>
    protected override void FocusFirst() => _name.Focus();

    private void Page(string title, string icon, StackPanel content)
    {
        var line = new StackPanel { Orientation = Orientation.Horizontal };
        line.Children.Add(new TextBlock { Text = icon, FontFamily = (FontFamily)Application.Current.Resources["Icons"], FontSize = 16, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 10, 0) });
        line.Children.Add(new TextBlock { Text = title });
        var item = new ListBoxItem { Content = line, Padding = new Thickness(8, 8, 8, 8), Margin = new Thickness(0, 0, 0, 2), Tag = Look.Scroll(content) };
        System.Windows.Automation.AutomationProperties.SetName(item, title);
        _pages.Items.Add(item);
    }

    private static StackPanel NewPage(string title)
    {
        var p = new StackPanel { Margin = new Thickness(22, 16, 22, 16) };
        p.Children.Add(new TextBlock { Text = title, FontSize = 18, FontWeight = FontWeights.SemiBold, Margin = new Thickness(0, 0, 0, 8) });
        return p;
    }

    /// <summary>An explanation that belongs to the check box above it.</summary>
    private static TextBlock Under(string s)
    {
        var t = Look.Note(s, 2);
        t.Margin = new Thickness(26, 2, 0, 0);
        return t;
    }

    private StackPanel General()
    {
        var st = App.Core.Settings;
        var p = NewPage("כללי");
        p.Children.Add(Text("שם המחשב (כפי שיופיע בטלפון)"));
        _name.Text = st.DeviceName;
        p.Children.Add(_name);

        p.Children.Add(Text("תיקיית הורדות", top: 12));
        var dirRow = new DockPanel();
        var browse = new Button { Content = "בחר…", Margin = new Thickness(6, 0, 0, 0) };
        browse.Click += (_, _) =>
        {
            var d = new Microsoft.Win32.OpenFolderDialog { InitialDirectory = Directory.Exists(_dir.Text) ? _dir.Text : "" };
            if (d.ShowDialog(this) == true) _dir.Text = d.FolderName;
        };
        DockPanel.SetDock(browse, Dock.Right);
        dirRow.Children.Add(browse);
        _dir.Text = st.DownloadDir;
        dirRow.Children.Add(_dir);
        p.Children.Add(dirRow);

        p.Children.Add(Text("קבצים שנפתחו רק לצפייה או הועתקו ללוח יימחקו אחרי", top: 12));
        foreach (var c in CleanupChoices) _cleanup.Items.Add(c.Label);
        _cleanup.SelectedIndex = Math.Max(0, Array.FindIndex(CleanupChoices, c => c.Hours == st.ViewCleanupHours));
        p.Children.Add(_cleanup);
        p.Children.Add(Look.Note("קבצים שהורדת בכפתור \"הורד\" נשמרים בתיקיית ההורדות ולא נמחקים."));

        p.Children.Add(Text("צבעי התוכנה", top: 12));
        foreach (var c in LookChoices) _look.Items.Add(c.Label);
        _look.SelectedIndex = Math.Max(0, Array.FindIndex(LookChoices, c => c.Value == st.Theme));
        p.Children.Add(_look);

        _tray.IsChecked = st.CloseToTray;
        p.Children.Add(_tray);
        _startup.IsChecked = Startup.Enabled;
        p.Children.Add(_startup);
        _sendTo.IsChecked = st.SendToMenu;
        p.Children.Add(_sendTo);
        p.Children.Add(Under("קליק ימני על קובץ, ואז \"שלח אל ← גשר בלוטוס\", שולח אותו לטלפון."));
        return p;
    }

    private StackPanel Connection()
    {
        var st = App.Core.Settings;
        var p = NewPage("חיבור");
        _reconnect.IsChecked = st.AutoReconnect;
        p.Children.Add(_reconnect);
        _direct.IsChecked = st.DirectMode != "off";
        p.Children.Add(_direct);
        p.Children.Add(Under("המחשב מתחבר לנקודה חמה זמנית של הטלפון, להעברות גדולות ולשליטה."));
        _wifiOnly.IsChecked = st.WifiOnly;
        p.Children.Add(_wifiOnly);
        p.Children.Add(Under("שני המכשירים צריכים להיות באותה רשת. בפעם הראשונה הטלפון מתחבר דרך \"הוסף מכשיר\" ואז \"חיבור בוויפי\"."));
        return p;
    }

    private StackPanel Privacy()
    {
        var st = App.Core.Settings;
        var p = NewPage("פרטיות ושליטה");
        var pw = new Button { Content = "שינוי הסיסמה של המחשב…", HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0) };
        pw.Click += (_, _) => new SetPasswordWindow(false) { Owner = this }.ShowDialog();
        p.Children.Add(pw);
        p.Children.Add(Look.Note("מכשיר שמתחבר למחשב בפעם הראשונה מתבקש להזין אותה."));

        _control.IsChecked = st.AllowControl;
        p.Children.Add(_control);
        p.Children.Add(Under("כדי שהטלפון יעבוד על מסך משלו ולא יפריע לך, אפשר להוסיף למחשב מסך וירטואלי (יש מנהלי התקן חינמיים), " +
                             "ולבחור אותו בטלפון במסך השליטה. שם אפשר גם לסמן \"אל תזיז לי את העכבר\"."));
        _clip.IsChecked = st.ShareClipboard;
        p.Children.Add(_clip);
        p.Children.Add(Under("טקסט שמעתיקים באחד המכשירים אפשר להדביק בשני."));
        return p;
    }

    private StackPanel Notices()
    {
        var st = App.Core.Settings;
        var p = NewPage("הודעות");
        p.Children.Add(Look.Note("מה להציג ליד השעון. הודעות על תקלות ובקשות סיסמה מוצגות תמיד.", 0));
        foreach (var (kind, label, detail) in NoticeChoices)
        {
            var c = Check(label);
            c.IsChecked = st.Shows(kind);
            _notices[kind] = c;
            p.Children.Add(c);
            p.Children.Add(Under(detail));
        }
        _notif.IsChecked = st.ShowPhoneNotifications;
        p.Children.Add(_notif);
        p.Children.Add(Under("כשזה כבוי, הן גם לא נשמרות בחלון \"התראות מהטלפון\". לגשר צ'אט ולגשר מייל יש בחירה משלהם, בהגדרות שלהם בטלפון."));
        return p;
    }

    private StackPanel Browser()
    {
        var p = NewPage("דפדפן");
        p.Children.Add(Text("הדפדפן הנפרד", bold: true));
        p.Children.Add(Look.Note("הדפדפן שהטלפון גולש בו דרך המחשב. הוא פועל ברקע, ולא נראה על המסך.", 0));
        var browser = new Button { Content = "חשבון ובחירת דפדפן…", HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 8, 0, 0) };
        browser.Click += (_, _) => new SeparateBrowserWindow { Owner = this }.ShowDialog();
        p.Children.Add(browser);

        p.Children.Add(Text("הדפדפן הרגיל בטלפון", bold: true, top: 18));
        p.Children.Add(Look.Note("כדי לראות בטלפון את הכרטיסיות שפתוחות עכשיו בכרום או באדג' שלך, מוסיפים להם תוסף, פעם אחת.", 0));
        var everyday = new Button { Content = "הוספת התוסף…", HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 8, 0, 0) };
        everyday.Click += (_, _) => new EverydayBrowserWindow { Owner = this }.ShowDialog();
        p.Children.Add(everyday);

        p.Children.Add(Text("רשימת האתרים המשותפת", bold: true, top: 18));
        p.Children.Add(Look.Note("איך כדאי לפתוח אתרים מסוימים בטלפון, לפי מה שמשתמשים אחרים בחרו. מה שבחרת בעצמך לאתר תמיד קודם לה.", 0));
        foreach (var c in SiteListChoices) _siteList.Items.Add(c.Label);
        _siteList.SelectedIndex = Math.Max(0, Array.FindIndex(SiteListChoices, c => c.Value == App.Core.Settings.SiteListMode));
        p.Children.Add(_siteList);
        var shared = App.Core.Shared;
        string Now() => (shared.Count switch { 0 => "אין עדיין אתרים ברשימה", 1 => "אתר אחד ברשימה", var n => $"{n} אתרים ברשימה" })
            + (DateTime.TryParse(shared.Date, System.Globalization.CultureInfo.InvariantCulture, out var d) ? $", מתאריך {d:dd/MM/yyyy}." : ".");
        var about = Look.Note(Now());
        var update = new Button { Content = "עדכן עכשיו", HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 8, 0, 0) };
        update.Click += async (_, _) =>
        {
            update.IsEnabled = false;
            about.Text = "בודק…";
            try { about.Text = (await shared.UpdateAsync() ? "הרשימה עודכנה. " : "אין רשימה חדשה יותר. ") + Now(); }
            catch (Exception ex) when (ex is System.Net.Http.HttpRequestException or OperationCanceledException) { about.Text = "אין גישה לרשימה כרגע. " + Now(); }
            catch (Exception ex) { about.Text = Heb.Of(ex); }
            update.IsEnabled = true;
        };
        p.Children.Add(update);
        p.Children.Add(about);
        return p;
    }

    private StackPanel Devices()
    {
        var st = App.Core.Settings;
        var p = NewPage("מכשירים מוכרים");
        p.Children.Add(Look.Note("המכשירים האלה מתחברים בלי סיסמה.", 0));
        _trusted.Margin = new Thickness(0, 8, 0, 6);
        p.Children.Add(_trusted);
        var forget = new Button { Content = "הסר מכשיר מוכר", HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0), IsEnabled = false };
        _trusted.SelectionChanged += (_, _) => forget.IsEnabled = _trusted.SelectedItem != null;
        forget.Click += (_, _) =>
        {
            if (_trusted.SelectedItem is not TrustedRow r) return;
            if (MessageBox.Show(this, $"להסיר את \"{st.NameFor(r.Fp, "המכשיר")}\" מהמכשירים המוכרים?\nבחיבור הבא תידרש שוב סיסמה.", "הסרת מכשיר מוכר",
                    MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No,
                    MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign) != MessageBoxResult.Yes) return;
            st.Forget(r.Fp);
            LoadTrusted();
        };
        p.Children.Add(forget);
        p.Children.Add(Text("טביעת האצבע של המחשב הזה", bold: true, top: 16));
        p.Children.Add(Text(Crypto.FingerprintDigits(App.Core.Me.Fp)));
        return p;
    }

    private StackPanel About()
    {
        var p = NewPage("אודות");
        p.Children.Add(Text($"גשר בלוטוס, גרסה {AppInfo.Version}"));
        var whatsNew = new Button { Content = "מה חדש…", Margin = new Thickness(0, 0, 8, 0) };
        whatsNew.Click += (_, _) => NewsWindow.WhatsNew(News.Own).ShowOver(this);
        var check = new Button { Content = "בדוק אם יש גרסה חדשה" };
        var said = Look.Note("", 6);
        check.Click += async (_, _) =>
        {
            check.IsEnabled = false;
            said.Text = "בודק…";
            try
            {
                await App.Core.News.UpdateAsync();
                var newer = App.Core.News.Newer;
                said.Text = newer.Count > 0 ? $"יצאה גרסה {newer[0].Version}." : "זו הגרסה החדשה ביותר.";
                if (newer.Count > 0 && IsVisible) NewsWindow.Update(newer).ShowOver(this);
            }
            catch (Exception ex)
            {
                Log.Write("news: " + ex.Message);
                said.Text = "אין עכשיו גישה לדף העדכונים. אפשר לנסות שוב אחר כך.";
            }
            finally { check.IsEnabled = true; }
        };
        var row = new WrapPanel { Margin = new Thickness(0, 10, 0, 0) };
        row.Children.Add(whatsNew);
        row.Children.Add(check);
        p.Children.Add(row);
        p.Children.Add(said);
        p.Children.Add(Text("ההעתק החי בדפדפן בנוי על rrweb (רישיון MIT, \u200fgithub.com/rrweb-io/rrweb).", top: 8));
        return p;
    }

    private void LoadTrusted() =>
        _trusted.ItemsSource = App.Core.Settings.Trusted
            .Select(t => new TrustedRow(t.Fp, $"{App.Core.Settings.NameFor(t.Fp, t.Name)}  ·  {Crypto.FingerprintDigits(t.Fp)}")).ToList();

    protected override bool Validate()
    {
        if (_name.Text.Trim().Length == 0) { _pages.SelectedIndex = 0; ShowError("הזן שם למחשב"); return false; }
        // A full path only: an empty or partial one would put received files somewhere unexpected (or nowhere).
        var dir = _dir.Text.Trim();
        bool dirOk;
        try { dirOk = Path.IsPathFullyQualified(dir) && dir.IndexOfAny(Path.GetInvalidPathChars()) < 0; }
        catch { dirOk = false; }
        if (!dirOk) { _pages.SelectedIndex = 0; ShowError("תיקיית הקבצים שמתקבלים צריכה להיות נתיב מלא, שמתחיל באות של כונן. אפשר לבחור אותה בכפתור \"בחר…\"."); return false; }
        var st = App.Core.Settings;
        st.DeviceName = _name.Text.Trim();
        st.DownloadDir = _dir.Text.Trim();
        st.CloseToTray = _tray.IsChecked == true;
        st.ViewCleanupHours = CleanupChoices[Math.Max(0, _cleanup.SelectedIndex)].Hours;
        st.AutoReconnect = _reconnect.IsChecked == true;
        st.WifiOnly = _wifiOnly.IsChecked == true;
        st.AllowControl = _control.IsChecked == true;
        st.DirectMode = _direct.IsChecked == true ? "auto" : "off";
        st.ShareClipboard = _clip.IsChecked == true;
        st.ShowPhoneNotifications = _notif.IsChecked == true;
        foreach (var (kind, c) in _notices) st.SetShows(kind, c.IsChecked == true);
        bool sendToChanged = st.SendToMenu != (_sendTo.IsChecked == true);
        st.SendToMenu = _sendTo.IsChecked == true;
        var siteList = SiteListChoices[Math.Max(0, _siteList.SelectedIndex)].Value;
        bool siteListChanged = st.SiteListMode != siteList;
        st.SiteListMode = siteList;
        st.Theme = LookChoices[Math.Max(0, _look.SelectedIndex)].Value;
        st.Save();
        Look.Apply(st.Theme);
        App.Core.ApplyWifiOnly();
        if (siteListChanged) App.Core.Shared.Refresh();
        if (sendToChanged) ShellSend.Sync(st.SendToMenu);
        if (!st.AllowControl)
        {
            ScreenSource.StopAll();
            foreach (var s in App.Core.Sessions)
            {
                s.Net?.StopAll(tell: true);
                s.Apps.StopAll("השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
            }
        }
        try { Startup.Enabled = _startup.IsChecked == true; }
        catch (Exception ex) { ShowError("לא הצלחתי לשנות את ההפעלה עם המחשב: " + Heb.Of(ex)); return false; }
        return true;
    }
}

/// <summary>"Start with Windows": a value under HKCU\...\Run (this user only).</summary>
public static class Startup
{
    private const string Key = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string Name = "גשר בלוטוס";
    /// <summary>The name version 0.2 used.</summary>
    private const string OldName = "BT Bridge";

    public static bool Enabled
    {
        get
        {
            using var k = Microsoft.Win32.Registry.CurrentUser.OpenSubKey(Key);
            return k?.GetValue(Name) is string || k?.GetValue(OldName) is string;
        }
        set
        {
            using var k = Microsoft.Win32.Registry.CurrentUser.CreateSubKey(Key);
            if (k.GetValue(OldName) != null) k.DeleteValue(OldName);
            if (value) k.SetValue(Name, $"\"{Environment.ProcessPath}\" --tray");
            else if (k.GetValue(Name) != null) k.DeleteValue(Name);
        }
    }
}

/// <summary>Searches for nearby Bluetooth devices and pairs with the chosen one.</summary>
public sealed class PairWindow : DialogBase
{
    private readonly ListBox _list = new() { Height = 220, DisplayMemberPath = "Label" };
    private readonly TextBlock _status = Text("");
    private bool _busy;

    public InTheHand.Net.BluetoothAddress? Paired { get; private set; }

    private sealed record Found(string Label, InTheHand.Net.BluetoothAddress Address);

    public PairWindow() : base("חיפוש וצימוד מכשיר", "צמד")
    {
        Body.Children.Add(Text("ודא שהבלוטוס בטלפון דלוק ושהטלפון גלוי (מסך הגדרות הבלוטוס פתוח בטלפון).", top: 0));
        Body.Children.Add(_status);
        Body.Children.Add(_list);
        var again = new Button { Content = "חפש שוב", HorizontalAlignment = HorizontalAlignment.Left };
        again.Click += async (_, _) => await Search();
        Body.Children.Add(again);
        Body.Children.Add(Error);
        _list.MouseDoubleClick += (_, _) => { if (Validate()) { } };
        Loaded += async (_, _) => await Search();
    }

    private async Task Search()
    {
        if (_busy) return;
        _busy = true;
        _status.Text = "מחפש מכשירים בסביבה… (כ-10 שניות)";
        _list.ItemsSource = null;
        try
        {
            var found = await Task.Run(() =>
            {
                using var c = new InTheHand.Net.Sockets.BluetoothClient();
                return c.DiscoverDevices().Where(d => !d.Authenticated)
                    .Select(d => new Found($"{(string.IsNullOrWhiteSpace(d.DeviceName) ? "מכשיר ללא שם" : d.DeviceName)}  ·  {d.DeviceAddress}", d.DeviceAddress))
                    .ToList();
            });
            _list.ItemsSource = found;
            _status.Text = found.Count == 0 ? "לא נמצאו מכשירים חדשים. אפשר לחפש שוב." : "בחר מכשיר ולחץ \"צמד\":";
        }
        catch (Exception ex) { _status.Text = "החיפוש נכשל: " + Heb.Of(ex); }
        _busy = false;
    }

    protected override bool Validate()
    {
        if (_list.SelectedItem is not Found f) { ShowError("בחר מכשיר מהרשימה"); return false; }
        if (_busy) return false;
        _busy = true;
        _status.Text = $"מצמד… אשר את הקוד בשני המכשירים.";
        _ = Task.Run(() => InTheHand.Net.Bluetooth.BluetoothSecurity.PairRequest(f.Address, null)).ContinueWith(t => Dispatcher.Invoke(() =>
        {
            _busy = false;
            if (t.IsCompletedSuccessfully && t.Result)
            {
                Paired = f.Address;
                DialogResult = true;
            }
            else
            {
                _status.Text = "";
                ShowError("הצימוד נכשל או בוטל.");
            }
        }));
        return false;
    }
}
