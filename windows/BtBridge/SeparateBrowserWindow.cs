using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Threading;
using BtBridge.Core;

namespace BtBridge;

/// <summary>
/// "The separate browser": which browser it is, and signing in to an account in it. The user signs in by themselves, in
/// an ordinary window of that browser; this program only opens the window and sees that it was closed.
/// </summary>
public sealed class SeparateBrowserWindow : Window
{
    private readonly RadioButton _chrome = new() { GroupName = "browser", Margin = new Thickness(0, 6, 0, 0) };
    private readonly RadioButton _edge = new() { GroupName = "browser", Margin = new Thickness(0, 4, 0, 0) };
    private readonly TextBlock _how = Line("", top: 12);
    private readonly Button _open = new() { Content = "פתח חלון להתחברות", Style = (Style)Application.Current.Resources["Primary"], HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 8, 0, 0) };
    private readonly TextBlock _status = new() { TextWrapping = TextWrapping.Wrap, FontWeight = FontWeights.SemiBold, Margin = new Thickness(0, 10, 0, 0) };
    private readonly DispatcherTimer _timer = new() { Interval = TimeSpan.FromSeconds(1) };
    private bool _opening;

    public SeparateBrowserWindow()
    {
        Title = "הדפדפן הנפרד";
        FlowDirection = FlowDirection.RightToLeft;
        FontFamily = new FontFamily("Segoe UI");
        FontSize = 14;
        Width = 500;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Icon = AppIcon.Window();

        var root = new StackPanel { Margin = new Thickness(20, 16, 20, 16) };
        root.Children.Add(Line("זה הדפדפן שהטלפון גולש בו דרך המחשב. הוא נפרד מהדפדפן הרגיל שלך, ויש לו התחברויות משלו."));
        root.Children.Add(Line("אם תתחבר בו לחשבון ותפעיל את הסנכרון, יופיעו בטלפון הסימניות, ההיסטוריה והכרטיסיות מהמכשירים האחרים שלך, והסיסמאות השמורות ימולאו באתרים.", top: 4));

        var chromeExe = Find("chrome");
        var edgeExe = Find("edge");
        _chrome.Content = "כרום (לחשבון גוגל)" + (chromeExe == null ? " - לא מותקן במחשב" : "");
        _edge.Content = "אדג' (לחשבון מיקרוסופט)" + (edgeExe == null ? " - לא מותקן במחשב" : "");
        _chrome.IsEnabled = chromeExe != null;
        _edge.IsEnabled = edgeExe != null;
        // What is really used: the other one, when the chosen one isn't installed.
        var used = BrowserHost.FindBrowser(App.Core.Settings.Browser);
        _chrome.IsChecked = used != null && used == chromeExe;
        _edge.IsChecked = used != null && used == edgeExe;
        root.Children.Add(Line("באיזה דפדפן להשתמש:", top: 10, bold: true));
        root.Children.Add(_chrome);
        root.Children.Add(_edge);
        root.Children.Add(Note("לכל אחד מהם התחברויות משלו: מה שמחובר באחד לא עובר לשני. הבחירה חלה מהפעם הבאה שהדפדפן נפתח בטלפון."));

        root.Children.Add(_how);
        root.Children.Add(_open);
        root.Children.Add(_status);
        root.Children.Add(Note("בחלון הזה אפשר גם לשמור סיסמה חדשה לאתר: מתחברים בו לאתר ומאשרים לדפדפן לשמור. מהטלפון אפשר רק להשתמש בסיסמאות שכבר נשמרו."));
        root.Children.Add(Note("גשר בלוטוס לא רואה את הסיסמאות ולא שולח אותן לטלפון. מי שמחובר מהטלפון למחשב הזה יוכל לגלוש בדפדפן הנפרד עם החשבון שלך."));
        var close = new Button { Content = "סגור", MinWidth = 90, HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 12, 0, 0), IsCancel = true };
        close.Click += (_, _) => Close();
        root.Children.Add(close);
        Content = root;

        _chrome.Checked += (_, _) => Choose("chrome");
        _edge.Checked += (_, _) => Choose("edge");
        _open.Click += async (_, _) => await OpenBrowser();
        _timer.Tick += (_, _) => Refresh();
        _timer.Start();
        Closed += (_, _) => _timer.Stop();
        Refresh();
    }

    /// <summary>This browser itself, and not the other one in its place.</summary>
    private static string? Find(string kind) =>
        BrowserHost.FindBrowser(kind) is { } exe && BrowserHost.KindOf(exe) == kind ? exe : null;

    private string? Chosen => _chrome.IsChecked == true ? Find("chrome") : _edge.IsChecked == true ? Find("edge") : null;

    private void Choose(string kind)
    {
        App.Core.Settings.Browser = kind;
        App.Core.Settings.Save();
        Refresh();
    }

    private void Refresh()
    {
        if (_opening) return;
        var exe = Chosen;
        _open.IsEnabled = exe != null;
        if (exe == null)
        {
            _how.Text = "";
            _status.Text = "כדי להשתמש בדפדפן הנפרד צריך שיהיה במחשב כרום או אדג'.";
            return;
        }
        bool chrome = BrowserHost.KindOf(exe) == "chrome";
        _how.Text = chrome
            ? "להתחברות: בחלון שייפתח לחץ על סמל האדם למעלה, התחבר לחשבון גוגל ואשר את הסנכרון. חכה כדקה, ואז סגור את החלון."
            : "להתחברות: בחלון שייפתח לחץ על סמל האדם למעלה, התחבר לחשבון מיקרוסופט והפעל את הסנכרון. חכה כדקה, ואז סגור את החלון.";
        if (BrowserHost.IsWindowOpen(exe))
        {
            _status.Foreground = Brushes.DarkOrange;
            _status.Text = "החלון פתוח. כל עוד הוא פתוח אי אפשר לגלוש מהטלפון, ולכן סגור אותו כשתסיים.";
            return;
        }
        var account = BrowserHost.AccountOf(exe);
        _status.Foreground = account != null ? Brushes.SeaGreen : (Brush)Application.Current.Resources["Muted"];
        _status.Text = account != null ? $"✓ מחובר לחשבון \u2066{account}\u2069" : "עוד לא מחובר לחשבון.";
    }

    private async Task OpenBrowser()
    {
        if (_opening || Chosen is not { } exe) return;
        if (BrowserHost.IsUsed(exe) && MessageBox.Show(this, "הדפדפן הנפרד בשימוש עכשיו מהטלפון. פתיחת החלון תסיים את הגלישה שם.\nלהמשיך?",
                "הדפדפן הנפרד", MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No,
                MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign) != MessageBoxResult.Yes) return;
        _opening = true;
        _open.IsEnabled = _chrome.IsEnabled = _edge.IsEnabled = false;
        _status.Foreground = (Brush)Application.Current.Resources["Muted"];
        _status.Text = "פותח…";
        string? error = null;
        // Not on the window's thread: closing the browser that is in use first can take seconds.
        try { await Task.Run(() => BrowserHost.OpenWindowAsync(exe)); }
        catch (Exception ex) { error = Heb.Of(ex); }
        _opening = false;
        _chrome.IsEnabled = Find("chrome") != null;
        _edge.IsEnabled = Find("edge") != null;
        Refresh();
        if (error != null && IsVisible)
            MessageBox.Show(this, "החלון לא נפתח: " + error, "הדפדפן הנפרד", MessageBoxButton.OK, MessageBoxImage.Error,
                MessageBoxResult.OK, MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign);
    }

    private static TextBlock Line(string s, double top = 0, bool bold = false) => new()
    {
        Text = s, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, top, 0, 4), FontWeight = bold ? FontWeights.SemiBold : FontWeights.Normal,
    };

    private static TextBlock Note(string s) => new()
    {
        Text = s, TextWrapping = TextWrapping.Wrap, FontSize = 12, Foreground = (Brush)Application.Current.Resources["Muted"], Margin = new Thickness(0, 8, 0, 0),
    };
}
