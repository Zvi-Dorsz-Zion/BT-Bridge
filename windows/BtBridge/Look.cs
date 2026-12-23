using System.Globalization;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Data;
using System.Windows.Interop;
using System.Windows.Media;
using BtBridge.Core;
using Microsoft.Win32;

namespace BtBridge;

/// <summary>
/// The colors of all the windows, light and dark (the shapes are in Look.xaml). Everything asks for a color by its name and
/// follows it, so a change shows at once in the windows that are open.
/// </summary>
public static class Look
{
    /// <summary>Name, light, dark.</summary>
    private static readonly (string Key, string Light, string Dark)[] Colors =
    {
        ("Bg", "#F5F7FA", "#111827"),
        ("Surface", "#FFFFFF", "#1B2433"),
        ("Line", "#DDE3EA", "#2E3A4D"),
        ("LineStrong", "#8391A5", "#6B7A92"),
        ("Text", "#0F172A", "#E5E9F0"),
        ("Muted", "#56647A", "#9FACBF"),
        ("Accent", "#2563EB", "#2563EB"),
        ("AccentText", "#FFFFFF", "#FFFFFF"),
        ("AccentInk", "#1D4ED8", "#8AB8FF"),
        ("Hover", "#EDF1F6", "#253146"),
        ("Selected", "#DBEAFE", "#23436E"),
        ("Success", "#15803D", "#4ADE80"),
        ("Danger", "#B91C1C", "#FCA5A5"),
        ("Warning", "#B45309", "#FBBF24"),
        ("NoticeBg", "#FEF3C7", "#3A2F14"),
        ("NoticeLine", "#F59E0B", "#8A6A1B"),
        ("NoticeText", "#5F2F0B", "#FCE7B2"),
    };

    public static bool Dark { get; private set; }

    /// <summary>Once, before the first window: the user's choice, and following Windows when it changes there.</summary>
    public static void Start(string choice)
    {
        Apply(choice);
        SystemEvents.UserPreferenceChanged += (_, e) =>
        {
            if (e.Category is UserPreferenceCategory.General or UserPreferenceCategory.Color or UserPreferenceCategory.Accessibility)
                Application.Current?.Dispatcher.BeginInvoke(() => Apply(_choice));
        };
    }

    private static string _choice = "auto";

    /// <param name="choice">"light", "dark", or "auto": as Windows is set for apps.</param>
    public static void Apply(string choice)
    {
        _choice = choice;
        Dark = choice == "dark" || (choice != "light" && WindowsIsDark());
        var res = Application.Current.Resources;
        foreach (var (key, light, dark) in Colors)
            res[key] = Brush(SystemParameters.HighContrast ? Contrast(key) : (Color)ColorConverter.ConvertFromString(Dark ? dark : light));
        foreach (Window w in Application.Current.Windows) TitleBar(w);
    }

    /// <summary>In Windows' high contrast mode, only the colors the user chose there.</summary>
    private static Color Contrast(string key) => key switch
    {
        "Bg" or "Surface" or "Hover" or "NoticeBg" => SystemColors.WindowColor,
        "Accent" or "Selected" => SystemColors.HighlightColor,
        "AccentText" => SystemColors.HighlightTextColor,
        "AccentInk" => SystemColors.HotTrackColor,
        _ => SystemColors.WindowTextColor,
    };

    private static SolidColorBrush Brush(Color c)
    {
        var b = new SolidColorBrush(c);
        b.Freeze();
        return b;
    }

    private static bool WindowsIsDark()
    {
        try
        {
            using var k = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize");
            return k?.GetValue("AppsUseLightTheme") is 0;
        }
        catch { return false; }
    }

    /// <summary>
    /// The common look of a window: its colors, title bar, and never taller than the screen. A window built in code calls this
    /// after its content is in place; with <paramref name="scroll"/> what doesn't fit is reached by scrolling.
    /// </summary>
    public static void Dress(Window w, bool scroll = false)
    {
        w.SetResourceReference(Control.BackgroundProperty, "Bg");
        w.SetResourceReference(Control.ForegroundProperty, "Text");
        w.MaxHeight = Math.Max(300, SystemParameters.WorkArea.Height - 8);
        if (scroll && w.Content is UIElement content)
        {
            w.Content = null;
            w.Content = Scroll(content);
        }
        if (new WindowInteropHelper(w).Handle != IntPtr.Zero) TitleBar(w);
        else w.SourceInitialized += (_, _) => TitleBar(w);
    }

    /// <summary>Content that scrolls up and down when there is no room for it. The keyboard goes to what is inside.</summary>
    public static ScrollViewer Scroll(UIElement content) => new()
    {
        Content = content, VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
        HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled, Focusable = false,
    };

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attribute, ref int value, int size);

    /// <summary>A dark title bar above a dark window (Windows 10 20H1 and later; before it nothing happens).</summary>
    private static void TitleBar(Window w)
    {
        try
        {
            var h = new WindowInteropHelper(w).Handle;
            if (h == IntPtr.Zero) return;
            int on = Dark && !SystemParameters.HighContrast ? 1 : 0;
            DwmSetWindowAttribute(h, 20, ref on, sizeof(int));
        }
        catch (Exception ex) { Log.Write("title bar: " + ex.Message); }
    }

    /// <summary>Text in one of the named colors.</summary>
    public static T Ink<T>(this T text, string color) where T : TextBlock
    {
        text.SetResourceReference(TextBlock.ForegroundProperty, color);
        return text;
    }

    /// <summary>A small explanation under something.</summary>
    public static TextBlock Note(string s, double top = 4) => new TextBlock
    {
        Text = s, TextWrapping = TextWrapping.Wrap, FontSize = 12, Margin = new Thickness(0, top, 0, 0),
    }.Ink("Muted");
}

/// <summary>What a control needs besides its usual properties.</summary>
public static class Ui
{
    /// <summary>An icon before the text of a button or a menu item: one character of the Windows icon font.</summary>
    public static readonly DependencyProperty IconProperty = DependencyProperty.RegisterAttached(
        "Icon", typeof(string), typeof(Ui), new PropertyMetadata("", (d, _) => Name(d)));

    public static string GetIcon(DependencyObject d) => (string)d.GetValue(IconProperty);
    public static void SetIcon(DependencyObject d, string value) => d.SetValue(IconProperty, value);

    /// <summary>On a panel: the buttons in it that have an icon show only the icon (the text stays for the tooltip and for screen readers).</summary>
    public static readonly DependencyProperty CompactProperty = DependencyProperty.RegisterAttached(
        "Compact", typeof(bool), typeof(Ui), new FrameworkPropertyMetadata(false, FrameworkPropertyMetadataOptions.Inherits));

    public static bool GetCompact(DependencyObject d) => (bool)d.GetValue(CompactProperty);
    public static void SetCompact(DependencyObject d, bool value) => d.SetValue(CompactProperty, value);

    /// <summary>A screen reader says the button's own text, also while only the icon shows.</summary>
    private static void Name(DependencyObject d)
    {
        if (d is not Button b) return;
        b.Loaded += (_, _) =>
        {
            if (AutomationProperties.GetName(b).Length == 0 && (b.Content as string ?? b.ToolTip as string) is { } text)
                AutomationProperties.SetName(b, text);
        };
    }
}

/// <summary>The icon of a file or folder in the list, by its kind.</summary>
public sealed class FileIcon : IValueConverter
{
    private static readonly Dictionary<string, string> Kinds = Kind(
        ("\uE91B", "jpg jpeg png gif bmp webp heic heif tif tiff svg"),
        ("\uE714", "mp4 mkv avi mov wmv webm 3gp m4v mpg mpeg"),
        ("\uE8D6", "mp3 m4a wav ogg oga opus flac aac wma amr"));

    private static Dictionary<string, string> Kind(params (string Icon, string Ext)[] all) =>
        all.SelectMany(k => k.Ext.Split(' ', StringSplitOptions.RemoveEmptyEntries).Select(e => (e, k.Icon)))
            .ToDictionary(x => "." + x.e, x => x.Icon, StringComparer.OrdinalIgnoreCase);

    public static string Of(RemoteItem i)
    {
        if (i.Saved) return "\uE735";
        if (i.IsDir) return "\uE8B7";
        // Not Path.GetExtension: a name from the phone may have characters that aren't allowed here.
        int dot = i.Name.LastIndexOf('.');
        return dot >= 0 && Kinds.TryGetValue(i.Name[dot..], out var icon) ? icon : "\uE8A5";
    }

    public object Convert(object value, Type targetType, object parameter, CultureInfo culture) => value is RemoteItem i ? Of(i) : "";
    public object ConvertBack(object value, Type targetType, object parameter, CultureInfo culture) => throw new NotSupportedException();
}
