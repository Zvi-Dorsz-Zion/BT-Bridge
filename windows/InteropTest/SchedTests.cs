using BtBridge.Core.GoogleChat;

/// <summary>"schedtest": what is asked of Google Chat for a scheduled message, and reading one back. Google itself isn't asked for anything.</summary>
static class SchedTests
{
    public static int Run()
    {
        int fails = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        const string head = "[0,3,1,\"iw\",null]";
        const long at = 1800000000000;

        string made = Json.Ser(GChat.ScheduleBody("dm/AB", "", "id1", "x", null, at, false));
        Check("SCHED-NEW", made == "[" + head + ",[[\"id1\",[null,null,[\"AB\"]]],null,null,\"x\",null,null,1,[[1800000000]]]]", made);
        string both = Json.Ser(GChat.ScheduleBody("space/S", "T", "id1", "y", null, at, true));
        Check("SCHED-CHANGE", both == "[" + head + ",[[\"id1\",[[\"S\"]],\"T\"],null,null,\"y\",null,null,null,[[1800000000]]],[[[8,[null,[1]]]],[4,5]]]", both);
        // Only the time: the text isn't named, so whatever is attached stays.
        string time = Json.Ser(GChat.ScheduleBody("dm/AB", "", "id1", null, null, at, true));
        Check("SCHED-TIME-ONLY", time == "[" + head + ",[[\"id1\",[null,null,[\"AB\"]]],null,null,null,null,null,null,[[1800000000]]],[[[8,[null,[1]]]]]]", time);

        var gc = new GChat(null);
        object[] Unsent(int type, object[] anns, object[] when) => Pb.M(1, Pb.M(1, "id1", 2, Pb.GroupId("dm/AB")), 4, "שלום לך", 5, anns, 7, type, 8, when);
        var bold = GChat.FormatAnnotations(new object[] { new object[] { 0L, 4L, 1L } });
        bold.AddRange(GChat.MentionAnnotations(new object[] { new object[] { 5L, 2L, "77", 3L } }));
        var r = gc.ReadScheduled("dm/AB", Unsent(1, bold.ToArray(), Pb.M(1, new object[] { "1800000000" })));
        string got = r == null ? "null" : Json.Ser(r);
        Check("SCHED-READ", r != null && (long)r["at"] == at && (string)r["text"] == "שלום לך" && r.ContainsKey("f") && r.ContainsKey("mn") && !r.ContainsKey("bad") && !r.ContainsKey("more"), got);
        Check("SCHED-NOT-A-DRAFT", gc.ReadScheduled("dm/AB", Unsent(2, null!, Pb.M(1, new object[] { 1800000000L }))) == null);
        Check("SCHED-OTHER-CHAT", gc.ReadScheduled("dm/CD", Unsent(1, null!, Pb.M(1, new object[] { 1800000000L }))) == null);
        var file = gc.ReadScheduled("dm/AB", Unsent(1, new object[] { Pb.M(1, 10, 10, Pb.M(1, "tok", 3, "a.pdf", 4, "application/pdf")) }, Pb.M(1, new object[] { 1800000000L }, 3, 1)));
        Check("SCHED-FILE-AND-FAILED", file != null && file.ContainsKey("more") && file.ContainsKey("bad"), file == null ? "null" : Json.Ser(file));

        Console.WriteLine(fails == 0 ? "SCHED OK" : $"SCHED FAILED {fails}");
        return fails == 0 ? 0 : 1;
    }
}
