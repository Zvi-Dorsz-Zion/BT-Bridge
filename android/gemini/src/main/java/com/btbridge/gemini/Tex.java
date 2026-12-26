package com.btbridge.gemini;

import java.util.HashMap;
import java.util.Map;

/** נוסחה של LaTeX כטקסט רגיל: סימנים, חזקות ושברים פשוטים. מה שלא מוכר נשאר כמו שהוא נכתב. */
final class Tex {
    private static final Map<String, String> SIGNS = new HashMap<>();
    private static final Map<Character, Character> UP = new HashMap<>(), DOWN = new HashMap<>();

    static {
        String[] all = {"alpha", "α", "beta", "β", "gamma", "γ", "delta", "δ", "epsilon", "ε", "varepsilon", "ε", "zeta", "ζ", "eta", "η", "theta", "θ", "iota", "ι", "kappa", "κ", "lambda", "λ", "mu", "μ", "nu", "ν", "xi", "ξ",
                "pi", "π", "rho", "ρ", "sigma", "σ", "tau", "τ", "phi", "φ", "varphi", "φ", "chi", "χ", "psi", "ψ", "omega", "ω", "Gamma", "Γ", "Delta", "Δ", "Theta", "Θ", "Lambda", "Λ", "Xi", "Ξ", "Pi", "Π", "Sigma", "Σ", "Phi", "Φ", "Psi", "Ψ", "Omega", "Ω",
                "times", "×", "cdot", "·", "div", "÷", "pm", "±", "mp", "∓", "leq", "≤", "le", "≤", "geq", "≥", "ge", "≥", "neq", "≠", "ne", "≠", "approx", "≈", "equiv", "≡", "sim", "∼", "propto", "∝", "infty", "∞", "sum", "∑", "prod", "∏", "int", "∫", "partial", "∂", "nabla", "∇",
                "to", "→", "rightarrow", "→", "leftarrow", "←", "Rightarrow", "⇒", "implies", "⇒", "Leftrightarrow", "⇔", "iff", "⇔", "in", "∈", "notin", "∉", "subset", "⊂", "subseteq", "⊆", "cup", "∪", "cap", "∩", "emptyset", "∅", "forall", "∀", "exists", "∃", "neg", "¬", "land", "∧", "lor", "∨",
                "ldots", "…", "dots", "…", "cdots", "⋯", "circ", "∘", "degree", "°", "angle", "∠", "perp", "⊥", "parallel", "∥", "quad", "  ", "qquad", "    ", "left", "", "right", "", "displaystyle", "", "lim", "lim", "log", "log", "ln", "ln", "sin", "sin", "cos", "cos", "tan", "tan", "max", "max", "min", "min"};
        for (int i = 0; i < all.length; i += 2) SIGNS.put(all[i], all[i + 1]);
        pairs(UP, "0123456789+-=()ni", "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾ⁿⁱ");
        pairs(DOWN, "0123456789+-=()", "₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎");
    }

    private static void pairs(Map<Character, Character> to, String a, String b) { for (int i = 0; i < a.length(); i++) to.put(a.charAt(i), b.charAt(i)); }

    static String plain(String s) { return new Tex(s).read(false).replaceAll(" {5,}", "    ").trim(); }

    private final String s;
    private int i;

    private Tex(String s) { this.s = s; }

    /** עד הסוף, או עד הסוגר שסוגר את הקבוצה הזו. */
    private String read(boolean group) {
        StringBuilder b = new StringBuilder();
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '}') { i++; if (group) break; continue; }
            if (c == '{') { i++; b.append(read(true)); }
            else if (c == '^' || c == '_') { i++; b.append(small(part(), c == '^' ? UP : DOWN, c)); }
            else if (c == '\\') { i++; b.append(command()); }
            else if (c == '&' || c == '\n') { i++; b.append(' '); }
            else { i++; b.append(c); }
        }
        return b.toString();
    }

    /** מה שבא אחרי פקודה: קבוצה, פקודה או תו אחד. */
    private String part() {
        while (i < s.length() && s.charAt(i) == ' ') i++;
        if (i >= s.length()) return "";
        char c = s.charAt(i++);
        return c == '{' ? read(true) : c == '\\' ? command() : String.valueOf(c);
    }

    private static String small(String x, Map<Character, Character> to, char sign) {
        StringBuilder b = new StringBuilder();
        for (char c : x.toCharArray()) {
            Character n = to.get(c);
            if (n == null) return x.length() == 1 ? sign + x : sign + "(" + x + ")";
            b.append(n);
        }
        return b.toString();
    }

    private String command() {
        if (i >= s.length()) return "";
        char c = s.charAt(i);
        if (!Character.isLetter(c)) {
            i++;
            return c == '\\' ? "\n" : c == ',' || c == ';' || c == ':' || c == ' ' ? " " : c == '!' ? "" : String.valueOf(c);
        }
        int from = i;
        while (i < s.length() && Character.isLetter(s.charAt(i)) && s.charAt(i) < 128) i++;
        if (i == from) { i++; return String.valueOf(c); }
        String n = s.substring(from, i);
        switch (n) {
            case "frac": case "dfrac": case "tfrac": { String a = part(), b = part(); return wrap(a) + "/" + wrap(b); }
            case "sqrt": {
                String root = "";
                if (i < s.length() && s.charAt(i) == '[') { int e = s.indexOf(']', i); if (e > 0) { root = small(s.substring(i + 1, e), UP, '^'); i = e + 1; } }
                return root + "√" + wrap(part());
            }
            case "text": case "mathrm": case "mathbf": case "mathbb": case "mathcal": case "mathit": case "operatorname": case "textbf": case "boxed": return part();
            case "overline": case "bar": case "vec": case "hat": return part() + (n.equals("vec") ? "\u20d7" : n.equals("hat") ? "\u0302" : "\u0305");
            case "begin": case "end": part(); return "";
        }
        String x = SIGNS.get(n);
        return x != null ? x : n;
    }

    private static String wrap(String x) { x = x.trim(); return x.length() < 2 || x.matches("[\\p{L}\\d.]+|√?\\(.*\\)") ? x : "(" + x + ")"; }
}
