using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using BtBridge.Core;

namespace BtBridge;

/// <summary>
/// The settings of a connected phone, as it describes them itself (PROTOCOL.md section 4, "settings"). A change goes to the phone at once,
/// unlike the other subjects of the settings window. Asked for again each time the subject is shown.
/// </summary>
public sealed class DeviceSettingsPanel : StackPanel
{
    private readonly ComboBox _which = new() { MinWidth = 220, HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 0, 0, 8) };
    private readonly TextBlock _said = Look.Note("", 0);
    private readonly StackPanel _list = new();
    private List<(string Fp, string Name)> _phones = new();
    private string _fp = "";
    private bool _filling;
    /// <summary>An answer to an earlier question, for another phone or from before, is left out.</summary>
    private int _turn;

    public DeviceSettingsPanel()
    {
        AutomationProperties.SetName(_which, "איזה טלפון");
        Children.Add(_which);
        Children.Add(_said);
        Children.Add(_list);
        _which.SelectionChanged += async (_, _) =>
        {
            if (_filling || _which.SelectedIndex < 0) return;
            _fp = _phones[_which.SelectedIndex].Fp;
            await Load();
        };
        Loaded += async (_, _) => await Refresh();
    }

    /// <summary>The connection now: it may be another one than when the list was made.</summary>
    private static Session? Phone(string fp) => App.Core.Sessions.FirstOrDefault(s => s.PeerFp == fp);

    private async Task Refresh()
    {
        _phones = App.Core.Sessions.Where(s => s.PeerOs == "android" && s.Has("settings")).Select(s => (s.PeerFp, App.Core.DisplayName(s))).ToList();
        if (_phones.All(p => p.Fp != _fp)) _fp = _phones.FirstOrDefault().Fp ?? "";
        _filling = true;
        _which.Items.Clear();
        foreach (var p in _phones) _which.Items.Add(p.Name);
        _which.SelectedIndex = _phones.FindIndex(p => p.Fp == _fp);
        _which.Visibility = _phones.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
        _filling = false;
        await Load();
    }

    private async Task Load()
    {
        int turn = ++_turn;
        _list.Children.Clear();
        if (Phone(_fp) is not { } s)
        {
            _said.Text = "אין עכשיו טלפון מחובר שאפשר לשנות את ההגדרות שלו מכאן. בטלפון צריכה להיות גרסה 0.16 ומעלה.";
            return;
        }
        _said.Text = "טוען…";
        try
        {
            var groups = DeviceSettings.Parse(await s.RequestAsync(new JsonObject { ["op"] = "settings-get" }));
            if (turn != _turn) return;
            _said.Text = $"שינוי כאן נשמר מיד ב\"{App.Core.DisplayName(s)}\", בלי \"שמור\".";
            foreach (var g in groups)
            {
                _list.Children.Add(new TextBlock { Text = g.Title, FontWeight = FontWeights.SemiBold, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 18, 0, 0) });
                foreach (var x in g.Items) Draw(x);
            }
        }
        catch (Exception ex) { if (turn == _turn) _said.Text = Heb.Of(ex); }
    }

    private void Draw(Setting x)
    {
        switch (x.Kind)
        {
            case DeviceSettings.Switch: Toggle(x); break;
            case DeviceSettings.Choice: Pick(x); break;
            case DeviceSettings.Text: Write(x); break;
            case DeviceSettings.Info:
            {
                bool ok = (bool)x.Value;
                _list.Children.Add(new TextBlock { Text = (ok ? "✓ " : "✗ ") + x.Title, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 10, 0, 0) }.Ink(ok ? "Success" : "Danger"));
                Detail(x, 18);
                break;
            }
        }
    }

    private void Detail(Setting x, double indent = 0)
    {
        if (x.Detail.Length == 0) return;
        var t = Look.Note(x.Detail);
        t.Margin = new Thickness(indent, 2, 0, 0);
        _list.Children.Add(t);
    }

    private void Toggle(Setting x)
    {
        var box = new CheckBox { Content = new TextBlock { Text = x.Title, TextWrapping = TextWrapping.Wrap }, IsChecked = (bool)x.Value, Margin = new Thickness(0, 12, 0, 0) };
        AutomationProperties.SetName(box, x.Title);
        // A click, and not every change of the mark: it is also put back from here.
        box.Click += async (_, _) =>
        {
            bool on = box.IsChecked == true;
            if (on && x.Ask.Length > 0 && MessageBox.Show(Window.GetWindow(this)!, x.Ask + "\n\nלהדליק בכל זאת?", x.Title, MessageBoxButton.YesNo, MessageBoxImage.Warning,
                    MessageBoxResult.No, MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign) != MessageBoxResult.Yes) { box.IsChecked = false; return; }
            if (!await Send(box, x, on)) box.IsChecked = !on;
        };
        _list.Children.Add(box);
        Detail(x, 26);
    }

    private void Pick(Setting x)
    {
        Title(x);
        var box = new ComboBox { MinWidth = 220, HorizontalAlignment = HorizontalAlignment.Left };
        AutomationProperties.SetName(box, x.Title);
        var values = x.Options!.Select(o => o.Value).ToList();
        foreach (var o in x.Options!) box.Items.Add(o.Label);
        int now = box.SelectedIndex = values.IndexOf((string)x.Value);
        box.SelectionChanged += async (_, _) =>
        {
            int to = box.SelectedIndex;
            if (to == now || to < 0) return;
            if (await Send(box, x, values[to])) now = to;
            else box.SelectedIndex = now;
        };
        _list.Children.Add(box);
        Detail(x);
    }

    private void Write(Setting x)
    {
        Title(x);
        var row = new DockPanel();
        var save = new Button { Content = "שמור בטלפון", Margin = new Thickness(6, 0, 0, 0), IsEnabled = false };
        var box = new TextBox { Text = (string)x.Value, FlowDirection = x.Ltr ? FlowDirection.LeftToRight : FlowDirection.RightToLeft };
        AutomationProperties.SetName(box, x.Title);
        var now = box.Text;
        box.TextChanged += (_, _) => save.IsEnabled = box.Text.Trim().Length > 0 && box.Text.Trim() != now;
        async Task Go()
        {
            if (!save.IsEnabled) return;
            var to = box.Text.Trim();
            if (await Send(row, x, to)) now = to;
            save.IsEnabled = box.Text.Trim().Length > 0 && box.Text.Trim() != now;
        }
        save.Click += async (_, _) => await Go();
        // Enter belongs to this field here, and not to the "save" of the whole window.
        box.KeyDown += async (_, e) =>
        {
            if (e.Key != Key.Enter) return;
            e.Handled = true;
            await Go();
        };
        DockPanel.SetDock(save, Dock.Right);
        row.Children.Add(save);
        row.Children.Add(box);
        _list.Children.Add(row);
        Detail(x);
    }

    private void Title(Setting x) =>
        _list.Children.Add(new TextBlock { Text = x.Title, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 12, 0, 4) });

    /// <summary>False when it wasn't changed; the user was told why.</summary>
    private async Task<bool> Send(UIElement from, Setting x, object value)
    {
        from.IsEnabled = false;
        try
        {
            var s = Phone(_fp) ?? throw new IOException("הטלפון לא מחובר עכשיו");
            await s.RequestAsync(new JsonObject { ["op"] = "settings-set", ["id"] = x.Id, ["value"] = DeviceSettings.Node(value) });
            return true;
        }
        catch (Exception ex)
        {
            MainWindow.Err(ex, $"\"{x.Title}\" לא השתנה.");
            return false;
        }
        finally { from.IsEnabled = true; }
    }
}
