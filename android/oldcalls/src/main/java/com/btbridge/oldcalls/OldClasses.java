package com.btbridge.oldcalls;

import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;
import com.android.tools.r8.origin.Origin;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.*;
import java.util.zip.*;
import javax.tools.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.*;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.tasks.*;
import org.objectweb.asm.*;
import org.w3c.dom.*;

/**
 * Makes assets/old.dex: every class of Android that something in the app names and that came after 4.4. Without them 4.4 refuses
 * whole classes that only mention one. What is really used there is written by hand (stubs); the others are only a name, with
 * nothing inside. Made anew from the classes of each build, so none can be forgotten.
 */
@CacheableTask
public abstract class OldClasses extends DefaultTask {
    private static final int OLD = 19;
    private static final Pattern NAMED = Pattern.compile("L(android/[\\w/$]+);");

    @Classpath public abstract ListProperty<RegularFile> getJars();
    @Classpath public abstract ListProperty<Directory> getDirs();
    @InputFiles @PathSensitive(PathSensitivity.RELATIVE) public abstract ConfigurableFileCollection getStubs();
    @InputFiles @PathSensitive(PathSensitivity.NAME_ONLY) public abstract ListProperty<RegularFile> getAndroid();
    @OutputDirectory public abstract DirectoryProperty getOut();

    /** Since when each class of Android is there. */
    private final Map<String, Integer> since = new HashMap<>();

    @TaskAction public void make() throws Exception {
        File jar = getAndroid().get().get(0).getAsFile();
        versions(new File(jar.getParentFile(), "data/api-versions.xml"));

        Set<String> named = new TreeSet<>();
        for (RegularFile f : getJars().get()) try (ZipFile z = new ZipFile(f.getAsFile())) {
            for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                ZipEntry x = e.nextElement();
                // The icons are thousands of classes that hold nothing but lines
                if (x.getName().endsWith(".class") && !x.getName().startsWith("META-INF/") && !x.getName().startsWith("androidx/compose/material/icons/"))
                    names(z.getInputStream(x).readAllBytes(), named);
            }
        }
        for (Directory d : getDirs().get()) if (d.getAsFile().exists()) try (Stream<Path> w = Files.walk(d.getAsFile().toPath())) {
            for (Path p : w.filter(x -> x.toString().endsWith(".class")).collect(Collectors.toList())) names(Files.readAllBytes(p), named);
        }

        List<byte[]> classes = new ArrayList<>();
        Set<String> done = byHand(jar, classes);
        int hand = classes.size();
        Deque<String> todo = new ArrayDeque<>(named);
        try (ZipFile z = new ZipFile(jar)) {
            while (!todo.isEmpty()) {
                String c = todo.pop();
                if (since.getOrDefault(c, 0) <= OLD || !done.add(c)) continue;
                ZipEntry e = z.getEntry(c + ".class");
                if (e == null) continue;
                ClassReader r = new ClassReader(z.getInputStream(e));
                ClassWriter w = new ClassWriter(0);
                // Not final. Only an interface keeps what is above it: a class would have the methods of its interfaces with nothing
                // in them, and 4.4 refuses whoever calls one
                String[] is = (r.getAccess() & Opcodes.ACC_INTERFACE) == 0 ? new String[0] : Arrays.stream(r.getInterfaces()).filter(i -> i.startsWith("android/") || since.getOrDefault(i, 1) <= OLD).toArray(String[]::new);
                w.visit(Opcodes.V1_8, r.getAccess() & ~Opcodes.ACC_FINAL, c, null, r.getSuperName(), is);
                w.visitEnd();
                classes.add(w.toByteArray());
                todo.add(r.getSuperName());
                todo.addAll(Arrays.asList(is));
            }
        }

        File out = getOut().get().getAsFile();
        Files.createDirectories(out.toPath());
        Path tmp = getTemporaryDir().toPath().resolve("dex");
        Files.createDirectories(tmp);
        D8Command.Builder d8 = D8Command.builder().addLibraryFiles(jar.toPath()).setMinApiLevel(OLD).setMode(CompilationMode.RELEASE).setOutput(tmp, OutputMode.DexIndexed);
        for (byte[] c : classes) d8.addClassProgramData(c, Origin.unknown());
        D8.run(d8.build());
        Path dex = out.toPath().resolve("old.dex");
        Files.move(tmp.resolve("classes.dex"), dex, StandardCopyOption.REPLACE_EXISTING);
        getLogger().lifecycle("old.dex: {} written by hand, {} names, {} bytes", hand, classes.size() - hand, Files.size(dex));
    }

    private void versions(File xml) throws Exception {
        if (!xml.exists()) throw new GradleException("No " + xml + ": without it there is no telling what Android 4.4 doesn't have");
        NodeList all = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml).getDocumentElement().getElementsByTagName("class");
        for (int i = 0; i < all.getLength(); i++) {
            Element e = (Element) all.item(i);
            String s = e.getAttribute("since");
            since.put(e.getAttribute("name"), s.isEmpty() ? 1 : Integer.parseInt(s.split("\\.")[0]));
        }
    }

    /** Every text in the class, whatever it is for: a name too many does no harm. */
    private static void names(byte[] b, Set<String> to) {
        ClassReader r = new ClassReader(b);
        char[] buf = new char[r.getMaxStringLength()];
        for (int i = 1; i < r.getItemCount(); i++) {
            int at = r.getItem(i);
            if (at == 0) continue;
            int tag = b[at - 1];
            if (tag == 7) { // a class
                String c = r.readUTF8(at, buf);
                if (c != null && c.startsWith("android/")) to.add(c);
                else if (c != null && c.startsWith("[")) add(c, to);
            } else if (tag == 1) { // a text: descriptors of fields and methods are among them
                int n = r.readUnsignedShort(at);
                String s = new String(b, at + 2, n, StandardCharsets.ISO_8859_1);
                if (s.contains("Landroid/")) add(s, to);
            }
        }
    }

    private static void add(String s, Set<String> to) {
        for (Matcher m = NAMED.matcher(s); m.find(); ) to.add(m.group(1));
    }

    private Set<String> byHand(File jar, List<byte[]> classes) throws IOException {
        Path dir = getTemporaryDir().toPath().resolve("stubs");
        if (Files.exists(dir)) try (Stream<Path> w = Files.walk(dir)) { for (Path p : w.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) Files.delete(p); }
        Files.createDirectories(dir);
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        StringWriter said = new StringWriter();
        try (StandardJavaFileManager files = javac.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            boolean ok = javac.getTask(said, files, null, Arrays.asList("-nowarn", "-source", "8", "-target", "8", "-bootclasspath", jar.getPath(), "-d", dir.toString()), null,
                files.getJavaFileObjectsFromFiles(getStubs().getFiles())).call();
            if (!ok) throw new GradleException("oldcalls/stubs:\n" + said);
        }
        Set<String> done = new HashSet<>();
        try (Stream<Path> w = Files.walk(dir)) {
            for (Path p : w.filter(x -> x.toString().endsWith(".class")).sorted().collect(Collectors.toList())) {
                byte[] b = Files.readAllBytes(p);
                classes.add(b);
                done.add(new ClassReader(b).getClassName());
            }
        }
        return done;
    }
}
