using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using BtBridge.Core;

namespace BtBridge;

/// <summary>What is new: in this version (after an update, and from "about"), or in a newer one that can be downloaded.</summary>
public sealed class NewsWindow : Window
{
    private readonly StackPanel _root = new() { Margin = new Thickness(20, 16, 20, 16) };
    private readonly WrapPanel _buttons = new() { Margin = new Thickness(0, 14, 0, 0) };

    private NewsWindow(string title)
    {
        Title = title;
        FlowDirection = FlowDirection.RightToLeft;
        FontFamily = new FontFamily("Segoe UI");
        FontSize = 14;
        Width = 480;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Icon = AppIcon.Window();
    }

    /// <summary>What is new in these versions.</summary>
    public static NewsWindow WhatsNew(IReadOnlyList<Release> releases)
    {
        var w = new NewsWindow("מה חדש בגשר בלוטוס");
        w.List(releases);
        w.Button("סגור", w.Close, primary: true).IsCancel = true;
        w.Finish();
        return w;
    }

    /// <summary>These are newer than this version. The user downloads the newest one, or answers when to hear about it again.</summary>
    public static NewsWindow Update(IReadOnlyList<Release> newer)
    {
        var news = App.Core.News;
        var last = newer[0];
        news.Told(last);
        var w = new NewsWindow($"יצאה גרסה {last.Version}");
        w._root.Children.Add(Line($"יצאה גרסה {last.Version} של גשר בלוטוס. אצלך מותקנת {AppInfo.Version}."));
        w.List(newer);
        w._root.Children.Add(Look.Note("בדף שנפתח מורידים את \u2066BtBridge.exe\u2069, יוצאים מגשר בלוטוס (בתפריט של הסמל ליד השעון), ומחליפים את הקובץ הישן בחדש. את הטלפון מעדכנים אחר כך מכאן, כשהוא מחובר.", 12));
        w.Button("הורדה", () =>
        {
            try { Process.Start(new ProcessStartInfo(News.DownloadPage) { UseShellExecute = true })?.Dispose(); }
            catch (Exception ex)
            {
                MessageBox.Show(w, Heb.Of(ex), w.Title, MessageBoxButton.OK, MessageBoxImage.Error, MessageBoxResult.OK, MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign);
                return;
            }
            w.Close();
        }, primary: true);
        w.Button("הזכר אחר כך", () => { news.Later(); w.Close(); });
        w.Button("דלג על הגרסה הזו", () => { news.Skip(last.Version); w.Close(); });
        w.Finish();
        return w;
    }

    public void ShowOver(Window owner)
    {
        Owner = owner;
        Show();
    }

    private void List(IReadOnlyList<Release> releases)
    {
        foreach (var r in releases)
        {
            _root.Children.Add(Line($"גרסה {r.Version}", top: _root.Children.Count > 0 ? 12 : 0, bold: true));
            foreach (var n in r.Notes)
            {
                var row = new DockPanel { Margin = new Thickness(0, 2, 0, 2) };
                var dot = new TextBlock { Text = "•", Width = 16 };
                DockPanel.SetDock(dot, Dock.Left);
                row.Children.Add(dot);
                row.Children.Add(new TextBlock { Text = n, TextWrapping = TextWrapping.Wrap });
                _root.Children.Add(row);
            }
        }
    }

    private Button Button(string label, Action act, bool primary = false)
    {
        var b = new Button { Content = label, MinWidth = 90, Margin = new Thickness(0, 0, 8, 6), IsDefault = primary };
        if (primary) b.Style = (Style)Application.Current.Resources["Primary"];
        b.Click += (_, _) => act();
        _buttons.Children.Add(b);
        return b;
    }

    private void Finish()
    {
        _root.Children.Add(_buttons);
        Content = _root;
        Look.Dress(this, scroll: true);
    }

    private static TextBlock Line(string s, double top = 0, bool bold = false) => new()
    {
        Text = s, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, top, 0, 4), FontWeight = bold ? FontWeights.SemiBold : FontWeights.Normal,
    };
}
