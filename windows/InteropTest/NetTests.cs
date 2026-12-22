using System.Net;
using BtBridge.Core;

/// <summary>"nettest": which addresses the phone's pages may reach through this computer (PROTOCOL.md section 11).</summary>
static class NetTests
{
    public static async Task<int> Run()
    {
        int fails = 0;
        void Check(bool ok, string what)
        {
            if (!ok) fails++;
            Console.WriteLine($"{(ok ? "ok" : "FAILED")} {what}");
        }
        foreach (var a in new[] { "8.8.8.8", "142.251.156.119", "100.63.255.255", "100.128.0.1", "172.15.0.1", "172.32.0.1", "192.0.1.1", "192.169.0.1",
            "198.17.0.1", "198.20.0.1", "223.255.255.255", "2a00:1450:4028:80c::200e", "2606:4700::1111", "::ffff:8.8.8.8", "64:ff9b::808:808", "2002:808:808::1" })
            Check(NetAddress.IsPublic(IPAddress.Parse(a)), "open: " + a);
        foreach (var a in new[] { "0.0.0.0", "10.0.0.1", "100.64.0.1", "100.127.255.255", "127.0.0.1", "127.255.255.255", "169.254.169.254", "172.16.0.1", "172.31.255.255",
            "192.0.0.1", "192.0.2.1", "192.168.0.100", "198.18.0.1", "198.19.0.1", "198.51.100.1", "203.0.113.1", "224.0.0.1", "239.255.255.250", "255.255.255.255",
            "::", "::1", "fe80::1", "fec0::1", "fc00::1", "fd12:3456::1", "ff02::1", "2001:db8::1", "2001::1", "::ffff:127.0.0.1", "::ffff:192.168.1.1", "::127.0.0.1",
            "64:ff9b::7f00:1", "64:ff9b::c0a8:1", "2002:7f00:1::1", "2002:c0a8:101::1" })
            Check(!NetAddress.IsPublic(IPAddress.Parse(a)), "closed: " + a);
        // Every address of this computer itself, also one that is an ordinary internet address.
        foreach (var a in WifiLinks.LocalIps()) Check(!NetAddress.MayReach(IPAddress.Parse(a)), "this computer: " + a);

        Console.WriteLine($"INFO internet over Wi-Fi: {WifiLinks.InternetOnWifi()}");

        async Task<int> Why(string host, int port = 80)
        {
            try { using var s = await NetAddress.ConnectAsync(host, port, NetAddress.MayReach, default); return -1; }
            catch (NetRefusedException ex) { return ex.Why; }
        }
        foreach (var h in new[] { "localhost", "127.0.0.1", "127.1", "2130706433", "0x7f.1", Dns.GetHostName() })
            Check(await Why(h) == NetRelay.Blocked, "refused by name: " + h);
        Check(await Why("no-such-site.invalid") == NetRelay.NoName, "no such name");
        Console.WriteLine(fails == 0 ? "NET OK" : $"NET FAILED {fails}");
        return fails == 0 ? 0 : 1;
    }
}
