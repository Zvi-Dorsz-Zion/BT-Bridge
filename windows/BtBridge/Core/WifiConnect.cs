using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// Connecting over Wi-Fi without Bluetooth (PROTOCOL.md section 9): the known port, the text of the QR code, and the
/// search on the network. The Android side has the same in WifiConnect.kt.
/// </summary>
public static class WifiConnect
{
    /// <summary>TCP for connections and UDP for the search.</summary>
    public const int Port = 28415;

    /// <summary>What the phone scans: who this computer is, and where.</summary>
    public static string QrText(string fp, int port, IEnumerable<string> ips) =>
        $"BTBRIDGE:1:{fp}:{port}:{string.Join(",", ips.Take(4))}";

    /// <summary>The address to type on the phone. The port only when it isn't the known one.</summary>
    public static string AddressText(string ip, int port) => port == Port ? ip : $"{ip}:{port}";

    public static bool IsSearch(byte[] packet)
    {
        if (packet.Length > 200) return false;
        try { return JsonNode.Parse(packet) is JsonObject o && o["btb"]?.GetValue<string>() == "find"; }
        catch { return false; }
    }

    public static byte[] Answer(string fp, int port, string? name)
    {
        var o = new JsonObject { ["btb"] = "here", ["fp"] = fp, ["port"] = port };
        if (name != null) o["name"] = name;
        return Crypto.Utf8(o.ToJsonString());
    }
}
