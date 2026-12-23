using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Threading;
using BtBridge.Core;

namespace BtBridge;

/// <summary>
/// "The everyday browser": how the user puts the extension in it (Core\EverydayBrowser.cs). A browser takes an extension from a
/// folder only by the user's own hand, so this prepares the folder, explains the steps, and shows when it worked.
/// </summary>
public sealed class EverydayBrowserWindow : Window
{
    private readonly TextBlock _status = new() { TextWrapping = TextWrapping.Wrap, FontWeight = FontWeights.SemiBold, Margin = new Thickness(0, 12, 0, 0) };
    private readonly DispatcherTimer _timer = new() { Interval = TimeSpan.FromSeconds(1) };

    public EverydayBrowserWindow()
    {
        Title = "הדפדפן הרגיל בטלפון";
        FlowDirection = FlowDirection.RightToLeft;
        FontFamily = new FontFamily("Segoe UI");
        FontSize = 14;
        Width = 520;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Icon = AppIcon.Window();

        var root = new StackPanel { Margin = new Thickness(20, 16, 20, 16) };
        root.Children.Add(Line("כך אפשר לראות בטלפון את הכרטיסיות שפתוחות בכרום או באדג' הרגיל שלך, עם כל ההתחברויות, ולהמשיך מהן. לשם כך צריך להוסיף לדפדפן תוסף, פעם אחת."));
        root.Children.Add(Line("איך מוסיפים:", top: 10, bold: true));
        // Each button copies what the user pastes right after it: first the address of the extensions page, and the folder only when it is asked for.
        root.Children.Add(Step("1.", "לחץ על הדפדפן שלך. הכתובת של דף התוספים תועתק. הדבק אותה בשורת הכתובת של הדפדפן, ולחץ אנטר.",
            "כרום: העתק את הכתובת", () => Copy("chrome://extensions"), "אדג': העתק את הכתובת", () => Copy("edge://extensions")));
        root.Children.Add(Step("2.", "בדף שנפתח הפעל את המתג \"מצב מפתח\", ולחץ על הכפתור לטעינת תוסף מתיקייה (\u2066Load unpacked\u2069)."));
        root.Children.Add(Step("3.", "ייפתח חלון לבחירת תיקייה. העתק כאן את הנתיב, הדבק אותו שם בשורה \"תיקייה\" שלמטה, ואשר.",
            "העתק את נתיב התיקייה", () => Copy(EverydayBrowser.Folder)));
        root.Children.Add(_status);
        root.Children.Add(Note("בזמן שהטלפון מציג כרטיסייה, הדפדפן מראה למעלה פס שלפיו התוסף מנפה באגים. זה רגיל, ונעלם בסוף. לחיצה על \"ביטול\" בפס מפסיקה את הצפייה."));
        root.Children.Add(Note("התוסף מדבר רק עם גשר בלוטוס, ורק בתוך המחשב הזה. מי שמחובר מהטלפון למחשב הזה יוכל לראות את הכרטיסיות הפתוחות ולפעול בהן. גלישה בסתר לא מוצגת."));
        root.Children.Add(Note("כדי להפסיק: כבה או הסר את התוסף בדף התוספים של הדפדפן."));
        var close = new Button { Content = "סגור", MinWidth = 90, HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 12, 0, 0), IsCancel = true };
        close.Click += (_, _) => Close();
        root.Children.Add(close);
        Content = root;

        _timer.Tick += (_, _) => Refresh();
        _timer.Start();
        Closed += (_, _) => _timer.Stop();
        Refresh();
    }

    /// <summary>The folder is there from the first button on, whichever one that is.</summary>
    private static void Copy(string text)
    {
        EverydayBrowser.Prepare();
        Clipboard.SetText(text);
    }

    private void Refresh()
    {
        var on = EverydayBrowser.Connected;
        _status.Foreground = on.Count > 0 ? Brushes.SeaGreen : (Brush)Application.Current.Resources["Muted"];
        _status.Text = on.Count > 0 ? "✓ מחובר: " + string.Join(", ", on.Select(b => b.Name))
            : EverydayBrowser.IsPrepared ? "התיקייה מוכנה. ממתין לדפדפן… (אחרי ההוספה זה יכול לקחת חצי דקה)" : "התוסף עוד לא הוכן.";
    }

    private UIElement Step(string number, string text, string? button = null, Action? act = null, string? second = null, Action? actSecond = null)
    {
        var body = new StackPanel();
        body.Children.Add(new TextBlock { Text = text, TextWrapping = TextWrapping.Wrap });
        if (button != null)
        {
            var row = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 4, 0, 0) };
            row.Children.Add(Press(button, act!));
            if (second != null) row.Children.Add(Press(second, actSecond!));
            body.Children.Add(row);
        }
        var line = new DockPanel { Margin = new Thickness(0, 6, 0, 2) };
        var n = new TextBlock { Text = number, Width = 22 };
        DockPanel.SetDock(n, Dock.Left);
        line.Children.Add(n);
        line.Children.Add(body);
        return line;
    }

    private Button Press(string label, Action act)
    {
        var b = new Button { Content = label, Margin = new Thickness(0, 0, 8, 0) };
        b.Click += (_, _) =>
        {
            try { act(); }
            catch (Exception ex)
            {
                MessageBox.Show(this, Heb.Of(ex), Title, MessageBoxButton.OK, MessageBoxImage.Error, MessageBoxResult.OK, MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign);
            }
            Refresh();
        };
        return b;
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
