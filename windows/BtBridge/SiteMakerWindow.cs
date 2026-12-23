using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using BtBridge.Core;

namespace BtBridge;

/// <summary>"An app from a site": asks for the address, finds the site's name and picture, and opens the page that makes the app (<see cref="SiteMaker"/>).</summary>
public sealed class SiteMakerWindow : Window
{
    private readonly TextBox _url = new() { FlowDirection = FlowDirection.LeftToRight, Padding = new Thickness(6), Margin = new Thickness(0, 4, 0, 0) };
    private readonly TextBlock _status = new() { TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 8, 0, 0), MinHeight = 20 };
    private readonly Button _go = new() { Content = "המשך בדפדפן", IsDefault = true, Style = (Style)Application.Current.Resources["Primary"] };
    private readonly CancellationTokenSource _stop = new();

    public SiteMakerWindow()
    {
        Title = "יצירת אפליקציה מאתר";
        FlowDirection = FlowDirection.RightToLeft;
        FontFamily = new FontFamily("Segoe UI");
        FontSize = 14;
        Width = 480;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Icon = AppIcon.Window();

        var root = new StackPanel { Margin = new Thickness(20, 16, 20, 16) };
        root.Children.Add(Line("כאן יוצרים מאתר אפליקציה לטלפון, שנפתחת דרך המחשב הזה. התוצאה היא קובץ להתקנה בטלפון."));
        root.Children.Add(Line("כתובת האתר:", top: 8));
        root.Children.Add(_url);
        root.Children.Add(_status);
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 8, 0, 0) };
        var close = new Button { Content = "סגור", MinWidth = 90, IsCancel = true, Margin = new Thickness(8, 0, 0, 0) };
        close.Click += (_, _) => Close();
        buttons.Children.Add(_go);
        buttons.Children.Add(close);
        root.Children.Add(buttons);
        root.Children.Add(new TextBlock
        {
            Text = "הדף שיוצר את האפליקציה נפתח בדפדפן שלך, אבל נמצא כולו במחשב הזה, ולא שולח כלום.",
            TextWrapping = TextWrapping.Wrap, FontSize = 12, Foreground = (Brush)Application.Current.Resources["Muted"], Margin = new Thickness(0, 10, 0, 0),
        });
        Content = root;
        _go.Click += async (_, _) => await Go();
        Closed += (_, _) => _stop.Cancel();
        Loaded += (_, _) => _url.Focus();
    }

    private async Task Go()
    {
        if (SiteMaker.Address(_url.Text) is not { } url)
        {
            Say("הכתובת לא תקינה. למשל: \u2066example.com\u2069", bad: true);
            return;
        }
        _go.IsEnabled = _url.IsEnabled = false;
        Say("מחפש את השם והסמל של האתר…");
        try
        {
            // A site that is slow isn't worth waiting for: the name and the picture can be chosen in the page too.
            using var time = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
            time.CancelAfter(TimeSpan.FromSeconds(15));
            var about = new SiteMaker.About(url, null, null);
            try { about = await Task.Run(() => SiteMaker.LookAsync(App.Core.Web, url, time.Token)); }
            catch (OperationCanceledException) when (!_stop.IsCancellationRequested) { }
            Process.Start(new ProcessStartInfo(SiteMaker.Prepare(about)) { UseShellExecute = true });
            Close();
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            Log.Write("site maker: " + ex);
            Say("הדף לא נפתח: " + Heb.Of(ex), bad: true);
            _go.IsEnabled = _url.IsEnabled = true;
        }
    }

    private void Say(string text, bool bad = false)
    {
        _status.Foreground = bad ? Brushes.Firebrick : (Brush)Application.Current.Resources["Muted"];
        _status.Text = text;
    }

    private static TextBlock Line(string s, double top = 0) => new() { Text = s, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, top, 0, 0) };
}
