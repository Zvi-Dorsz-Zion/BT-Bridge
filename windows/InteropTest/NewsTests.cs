using BtBridge.Core;

/// <summary>"What's new", and telling that a newer version is out (Core\News.cs). Without the internet: the list is put where the last one that came is kept.</summary>
internal static class NewsTests
{
    public static int Run()
    {
        int fails = 0;
        void Check(string name, bool ok) { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED")}"); if (!ok) fails++; }
        var was = Log.Dir;
        Log.Dir = Path.Combine(Path.GetTempPath(), "btb-news-test");
        if (Directory.Exists(Log.Dir)) Directory.Delete(Log.Dir, true);
        Directory.CreateDirectory(Log.Dir);
        try
        {
            Check("NEWS-OWN", News.Own.Count >= 2 && News.Own.All(r => r.Notes.Count > 0));
            Check("NEWS-BAD", News.Parse("not a list") == null && News.Parse("{}") == null && News.Parse("{\"versions\":[{\"version\":\"x\"}]}")?.Count == 0);
            File.WriteAllText(Path.Combine(Log.Dir, "news.json"),
                "{\"versions\":[{\"version\":\"0.1.0\",\"notify\":true},{\"version\":\"98.0.0\",\"notify\":true,\"notes\":[\"א\"]},{\"version\":\"99.0.0\",\"notes\":[\"ב\"]}]}");
            var st = new AppSettings();
            var n = new News(st);
            Check("NEWS-NEWER", string.Join(" ", n.Newer.Select(r => r.Version)) == "99.0.0 98.0.0");
            Check("NEWS-DUE", n.Due?.Version == "98.0.0"); // the newest one wasn't meant to be told about
            var key = n.Key(n.Due!);
            n.Later();
            Check("NEWS-LATER", n.Due == null);
            st.NewsRemindAt = DateTime.UtcNow.AddMinutes(-1);
            Check("NEWS-AGAIN", n.Due is { } again && n.Key(again) != key);
            st.SetShows(NoticeKind.Updates, false);
            Check("NEWS-OFF", n.Due == null);
            st.SetShows(NoticeKind.Updates, true);
            n.Skip("97.0.0");
            Check("NEWS-SKIP-OLDER", n.Due != null);
            n.Skip("98.0.0");
            Check("NEWS-SKIP", n.Due == null);

            Check("NEWS-UNSEEN", n.Unseen().Count == 1);
            n.Seen("0.14.0");
            Check("NEWS-UNSEEN-SINCE", n.Unseen().Count >= 1 && n.Unseen().All(r => AppInfo.Compare(r.Version, "0.14.0") > 0 && AppInfo.Compare(r.Version, AppInfo.Version) <= 0));
            n.Seen(AppInfo.Version);
            n.Seen("0.1.0");
            Check("NEWS-SEEN", n.Unseen().Count == 0 && AppSettings.Load().NewsSeen == AppInfo.Version);
        }
        finally { Log.Dir = was; }
        return fails;
    }
}
