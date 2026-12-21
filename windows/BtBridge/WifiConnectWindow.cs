using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Threading;
using BtBridge.Core;

namespace BtBridge;

/// <summary>
/// "Connect over Wi-Fi" (PROTOCOL.md section 9): the code a phone scans, or the address to type there.
/// Only while this window is open can a device that isn't known yet connect over the network.
/// </summary>
public sealed class WifiConnectWindow : Window
{
    private readonly Image _qr = new() { Width = 240, Height = 240, Margin = new Thickness(0, 10, 0, 6), HorizontalAlignment = HorizontalAlignment.Center };
    private readonly TextBox _address = new() { IsReadOnly = true, FlowDirection = FlowDirection.LeftToRight, TextAlignment = TextAlignment.Center, FontSize = 16 };
    private readonly TextBlock _status = new() { TextWrapping = TextWrapping.Wrap, FontWeight = FontWeights.SemiBold, Margin = new Thickness(0, 10, 0, 0) };
    private readonly DispatcherTimer _timer = new() { Interval = TimeSpan.FromSeconds(2) };
    private readonly long _openedAt = Environment.TickCount64;
    private readonly HashSet<string> _known = App.Core.Settings.Trusted.ToList().Select(t => t.Fp).ToHashSet();
    private string _shown = "";
    private bool _connected;

    /// <summary>The window closes by itself, so it isn't left open to new devices.</summary>
    private const long MaxOpenMs = 15 * 60_000;

    public WifiConnectWindow()
    {
        Title = "חיבור בוויפי";
        FlowDirection = FlowDirection.RightToLeft;
        FontFamily = new FontFamily("Segoe UI");
        FontSize = 14;
        Width = 460;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.CanMinimize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Icon = AppIcon.Window();

        var root = new StackPanel { Margin = new Thickness(20, 16, 20, 16) };
        root.Children.Add(Line("בטלפון: פתח את גשר בלוטוס, הקש \"התחבר בוויפי\" וסרוק את הקוד. שני המכשירים צריכים להיות באותה רשת. אין צורך באינטרנט ולא בבלוטוס."));
        RenderOptions.SetBitmapScalingMode(_qr, BitmapScalingMode.NearestNeighbor);
        root.Children.Add(_qr);
        root.Children.Add(Line("אפשר גם להקליד בטלפון את הכתובת:"));
        root.Children.Add(_address);
        root.Children.Add(Line("אם הקלדת כתובת, הטלפון יציג מספר. ודא שהוא זהה למספר הזה:", top: 10));
        root.Children.Add(new TextBlock
        {
            Text = Crypto.FingerprintAllDigits(App.Core.Me.Fp), FlowDirection = FlowDirection.LeftToRight,
            FontSize = 18, FontWeight = FontWeights.SemiBold, HorizontalAlignment = HorizontalAlignment.Center,
        });
        root.Children.Add(_status);
        root.Children.Add(Note("מכשיר חדש יכול להתחבר בוויפי רק כשהחלון הזה פתוח, והוא יתבקש להזין את הסיסמה של המחשב. מכשירים מוכרים מתחברים גם כשהוא סגור."));
        root.Children.Add(Note("אם הטלפון לא מצליח להתחבר: ייתכן שחומת האש של ווינדוס חוסמת את גשר בלוטוס ברשת הזו. צריך לאשר אותו בהגדרות חומת האש."));
        var close = new Button { Content = "סגור", MinWidth = 90, HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 12, 0, 0), IsCancel = true };
        close.Click += (_, _) => Close();
        root.Children.Add(close);
        Content = root;

        App.Core.AcceptNewOverWifi = true;
        App.Core.SessionsChanged += OnSessions;
        _timer.Tick += (_, _) =>
        {
            if (Environment.TickCount64 - _openedAt > MaxOpenMs) Close();
            else Refresh();
        };
        _timer.Start();
        Closed += (_, _) =>
        {
            _timer.Stop();
            App.Core.AcceptNewOverWifi = false;
            App.Core.SessionsChanged -= OnSessions;
        };
        Refresh();
    }

    private static TextBlock Line(string s, double top = 0) => new() { Text = s, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, top, 0, 4) };

    private static TextBlock Note(string s) => new()
    {
        Text = s, TextWrapping = TextWrapping.Wrap, FontSize = 12, Foreground = (Brush)Application.Current.Resources["Muted"], Margin = new Thickness(0, 8, 0, 0),
    };

    /// <summary>The computer's addresses change when it moves to another network: the code follows them.</summary>
    private void Refresh()
    {
        if (_connected) return;
        List<string> ips;
        try { ips = WifiLinks.LocalIps().Where(ip => !ip.StartsWith("169.254.")).ToList(); }
        catch (Exception ex) { Log.Write("wifi window, addresses: " + ex.Message); return; }
        int port = App.Core.Wifi.Port;
        var text = ips.Count == 0 || port == 0 ? "" : WifiConnect.QrText(App.Core.Me.Fp, port, ips);
        if (text == _shown && text.Length > 0) return;
        _shown = text;
        if (text.Length == 0)
        {
            _qr.Source = null;
            _address.Text = "";
            _status.Text = "המחשב לא מחובר עכשיו לשום רשת. חבר אותו לרשת, והקוד יופיע כאן.";
            return;
        }
        _qr.Source = NoAppSendWindow.MakeQr(text);
        // Usually one address; with several, the first is the Wi-Fi one.
        _address.Text = string.Join("   ", ips.Take(3).Select(ip => WifiConnect.AddressText(ip, port)));
        _status.Text = "מחכה לטלפון…";
    }

    private void OnSessions() => Dispatcher.BeginInvoke(() =>
    {
        if (_connected) return;
        // A new device first: a known phone may come back by itself just now.
        var s = App.Core.Sessions.Where(x => x.WifiAddress != null && x.CreatedAt >= _openedAt).OrderBy(x => _known.Contains(x.PeerFp)).FirstOrDefault();
        if (s == null) return;
        if (_known.Contains(s.PeerFp))
        {
            _status.Text = $"✓ {App.Core.DisplayName(s)} (מכשיר מוכר) התחבר. אפשר להמשיך ולחבר מכשיר חדש.";
            return;
        }
        // One new device for each opening of the window.
        _connected = true;
        App.Core.AcceptNewOverWifi = false;
        _qr.Source = null;
        _qr.Visibility = Visibility.Collapsed;
        _status.Text = $"✓ {App.Core.DisplayName(s)} התחבר.";
        _status.Foreground = Brushes.SeaGreen;
    });
}
