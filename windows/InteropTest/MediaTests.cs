using BtBridge.Core;

/// <summary>"mediatest": the names of players, and what Windows tells of what plays now (PROTOCOL.md section 7, "media"). With "press &lt;part of a title&gt;" that one is also stopped, and goes on.</summary>
static class MediaTests
{
    public static async Task<int> Run(string? title)
    {
        int fails = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        Check("MEDIA-NAMES", MediaPlayers.AppName("Chrome.UserData.Profile1") == "כרום" && MediaPlayers.AppName("Spotify.exe") == "Spotify"
            && MediaPlayers.AppName(@"C:\x y\Player.exe") == "Player" && MediaPlayers.AppName("SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify") == "SpotifyMusic");
        var now = await MediaPlayers.ReadAsync();
        Check("MEDIA-READ", now["items"] != null);
        // Not the names of what the user listens to: only how many.
        Console.WriteLine($"players: {now["items"]!.AsArray().Count}, volume told: {now["vol"] != null}");
        if (title != null)
        {
            async Task<System.Text.Json.Nodes.JsonNode?> Mine() => (await MediaPlayers.ReadAsync())["items"]!.AsArray().FirstOrDefault(x => x!["title"]?.GetValue<string>().Contains(title) == true);
            var it = await Mine();
            Check("MEDIA-FOUND", it != null);
            if (it == null) return 1;
            Console.WriteLine(System.Text.RegularExpressions.Regex.Unescape(it.ToJsonString()));
            async Task Do(string a, int v = 0) { await MediaPlayers.DoAsync(new() { ["a"] = a, ["id"] = it["id"]!.GetValue<string>(), ["v"] = v }); await Task.Delay(700); }
            await Do("pause"); Check("MEDIA-PAUSE", (await Mine())?["state"]?.GetValue<string>() == "pause");
            await Do("play"); Check("MEDIA-PLAY", (await Mine())?["state"]?.GetValue<string>() == "play");
            await Do("seek", 20); var at = (await Mine())?["pos"]?.GetValue<int>(); Check("MEDIA-SEEK", at is >= 20 and <= 23, $"{at}");
            int vol = now["vol"]?.GetValue<int>() ?? -1;
            if (vol >= 0) { await MediaPlayers.DoAsync(new() { ["a"] = "vol", ["v"] = vol }); Check("MEDIA-VOLUME", Math.Abs((await MediaPlayers.ReadAsync())["vol"]!.GetValue<int>() - vol) <= 1); }
        }
        try { await MediaPlayers.DoAsync(new() { ["a"] = "pause", ["id"] = "none#0" }); Check("MEDIA-GONE", false); }
        catch (RemoteException ex) { Check("MEDIA-GONE", ex.Code == "notfound", ex.Code); }
        Console.WriteLine(fails == 0 ? "OK" : "FAIL");
        return fails == 0 ? 0 : 1;
    }
}
