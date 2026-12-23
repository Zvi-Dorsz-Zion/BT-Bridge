// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
#nullable disable
using System.Diagnostics;
using System.Globalization;
using System.Text;

namespace BtBridge.Core.GoogleChat
{
    /// <summary>
    /// גישה לשדות בפורמט PBLite של גוגל: הודעת protobuf כמערך JSON.
    /// מערך עם תגית ("dfe.…") בתא הראשון: שדה n בתא n. בלי תגית: שדה n בתא n-1.
    /// שדות עם מספר גבוה יכולים להופיע באובייקט בסוף המערך ({"12": …}).
    /// </summary>
    static class Pb
    {
        public static object F(object a, int f)
        {
            var arr = a as object[];
            if (arr == null || arr.Length == 0) return null;
            var last = arr[arr.Length - 1] as Dictionary<string, object>;
            if (last != null)
            {
                object v;
                if (last.TryGetValue(f.ToString(CultureInfo.InvariantCulture), out v)) return v;
            }
            var tag = arr[0] as string;
            int i = tag != null && tag.StartsWith("dfe.") ? f : f - 1;
            return i >= 0 && i < arr.Length && !(arr[i] is Dictionary<string, object>) ? arr[i] : null;
        }
        public static object P(object a, params int[] path)
        {
            foreach (int f in path) { a = F(a, f); if (a == null) return null; }
            return a;
        }
        public static string S(object a, params int[] path)
        {
            var v = P(a, path);
            return v == null || v is object[] ? "" : Convert.ToString(v, CultureInfo.InvariantCulture);
        }
        public static long L(object a, params int[] path)
        {
            var v = P(a, path);
            if (v == null || v is object[]) return 0;
            if (v is bool) return (bool)v ? 1 : 0;
            long r;
            if (v is string) return long.TryParse((string)v, NumberStyles.Integer, CultureInfo.InvariantCulture, out r) ? r : 0;
            try { return Convert.ToInt64(v, CultureInfo.InvariantCulture); } catch { return 0; }
        }
        public static bool B(object a, params int[] path)
        {
            var v = P(a, path);
            if (v is bool) return (bool)v;
            return L(a, path) != 0;
        }
        public static object[] A(object a, params int[] path)
        {
            return P(a, path) as object[] ?? new object[0];
        }
        /// <summary>בונה הודעה: זוגות של (מספר שדה, ערך). בלי תגית, שדה n בתא n-1.</summary>
        public static object[] M(params object[] pairs)
        {
            int max = 0;
            for (int i = 0; i < pairs.Length; i += 2) max = Math.Max(max, (int)pairs[i]);
            var arr = new object[max];
            for (int i = 0; i + 1 < pairs.Length; i += 2) arr[(int)pairs[i] - 1] = pairs[i + 1];
            return arr;
        }

        public static object[] GroupId(string gid)
        {
            int slash = gid.IndexOf('/');
            string kind = slash > 0 ? gid.Substring(0, slash) : "space", id = slash > 0 ? gid.Substring(slash + 1) : gid;
            return kind == "dm" ? M(3, new object[] { id }) : M(1, new object[] { id });
        }
        public static string GroupStr(object g)
        {
            string s = S(g, 1, 1);
            if (s.Length > 0) return "space/" + s;
            s = S(g, 3, 1);
            return s.Length > 0 ? "dm/" + s : "";
        }
        public static object[] TopicId(string gid, string topic) { return M(2, topic, 3, GroupId(gid)); }
        public static object[] MessageId(string gid, string topic, string msg)
        {
            return M(1, M(4, TopicId(gid, topic)), 2, msg);
        }
    }

    /// <summary>ממיר protobuf בינארי (התשובה של העלאת קובץ) לפורמט PBLite.</summary>
    static class Proto
    {
        static ulong Var(byte[] b, ref int i)
        {
            ulong r = 0; int s = 0;
            while (true) { byte x = b[i++]; r |= (ulong)(x & 0x7F) << s; s += 7; if ((x & 0x80) == 0) return r; }
        }

        static bool LooksText(byte[] b)
        {
            try
            {
                string s = new UTF8Encoding(false, true).GetString(b);
                foreach (char c in s) if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') return false;
                return true;
            }
            catch { return false; }
        }

        public static object[] ToPblite(byte[] b)
        {
            var fields = new SortedDictionary<int, object>();
            int i = 0;
            while (i < b.Length)
            {
                ulong key = Var(b, ref i);
                int f = (int)(key >> 3), wt = (int)(key & 7);
                object v;
                if (wt == 0) v = (long)Var(b, ref i);
                else if (wt == 2)
                {
                    int len = (int)Var(b, ref i);
                    var sub = new byte[len];
                    Array.Copy(b, i, sub, 0, len);
                    i += len;
                    if (LooksText(sub)) v = Encoding.UTF8.GetString(sub);
                    else { try { v = ToPblite(sub); } catch { v = Convert.ToBase64String(sub); } }
                }
                else if (wt == 1) { v = BitConverter.ToInt64(b, i); i += 8; }
                else if (wt == 5) { v = BitConverter.ToInt32(b, i); i += 4; }
                else throw new FormatException("wire type " + wt);
                if (f > 0) fields[f] = v;
            }
            int max = 0;
            foreach (var k in fields.Keys) max = Math.Max(max, k);
            var arr = new object[max];
            foreach (var kv in fields) arr[kv.Key - 1] = kv.Value;
            return arr;
        }
    }

    static class ImageTools
    {
        public static byte[] ToJpeg(byte[] raw, int maxSide, int quality, bool square)
        {
            byte[] result = null;
            Exception error = null;
            var t = new Thread(() =>
            {
                try { result = Convert(raw, maxSide, quality, square); }
                catch (Exception e) { error = e; }
            });
            t.SetApartmentState(ApartmentState.STA);
            t.IsBackground = true;
            t.Start();
            t.Join(60000);
            if (error != null) throw new Exception("לא ניתן לפתוח את התמונה");
            if (result == null) throw new Exception("עיבוד התמונה לקח יותר מדי זמן");
            return result;
        }

        static byte[] Convert(byte[] raw, int maxSide, int quality, bool square)
        {
            using (var ms = new MemoryStream(raw))
            {
                var dec = System.Windows.Media.Imaging.BitmapDecoder.Create(ms,
                    System.Windows.Media.Imaging.BitmapCreateOptions.IgnoreColorProfile,
                    System.Windows.Media.Imaging.BitmapCacheOption.OnLoad);
                var frame = dec.Frames[0];
                double w = frame.PixelWidth, h = frame.PixelHeight;
                System.Windows.Rect src = new System.Windows.Rect(0, 0, w, h);
                int ow, oh;
                if (square)
                {
                    ow = oh = maxSide;
                    double s = Math.Min(w, h);
                    double scale = maxSide / s;
                    src = new System.Windows.Rect(-(w - s) / 2 * scale, -(h - s) / 2 * scale, w * scale, h * scale);
                }
                else
                {
                    double scale = Math.Min(1.0, maxSide / Math.Max(w, h));
                    ow = Math.Max(1, (int)Math.Round(w * scale)); oh = Math.Max(1, (int)Math.Round(h * scale));
                    src = new System.Windows.Rect(0, 0, ow, oh);
                }
                var dv = new System.Windows.Media.DrawingVisual();
                using (var dc = dv.RenderOpen())
                {
                    dc.DrawRectangle(System.Windows.Media.Brushes.White, null, new System.Windows.Rect(0, 0, ow, oh));
                    dc.DrawImage(frame, src);
                }
                System.Windows.Media.RenderOptions.SetBitmapScalingMode(dv, System.Windows.Media.BitmapScalingMode.HighQuality);
                var rtb = new System.Windows.Media.Imaging.RenderTargetBitmap(ow, oh, 96, 96, System.Windows.Media.PixelFormats.Pbgra32);
                rtb.Render(dv);
                var enc = new System.Windows.Media.Imaging.JpegBitmapEncoder { QualityLevel = quality };
                enc.Frames.Add(System.Windows.Media.Imaging.BitmapFrame.Create(rtb));
                using (var outMs = new MemoryStream())
                {
                    enc.Save(outMs);
                    return outMs.ToArray();
                }
            }
        }
    }
}
