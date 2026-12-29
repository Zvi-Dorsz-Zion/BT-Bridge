package com.btbridge.oldcalls;

import com.android.build.api.instrumentation.*;
import java.util.*;
import org.objectweb.asm.*;

/** Calls in Compose that Android 4.4 doesn't have go through com.btbridge.old.Old, which makes the very same call from Android 5.0 on. */
public abstract class OldCalls implements AsmClassVisitorFactory<InstrumentationParameters.None> {
    /** name+descriptor -> the class that declares it. The owner in the code may be a class of Compose that extends it. */
    static final Map<String, String> CALLS = new HashMap<>();
    private static void add(String owner, String... m) { for (String x : m) CALLS.put(x, owner); }
    static {
        add("android/view/View", "setElevation(F)V", "getElevation()F", "setClipToOutline(Z)V", "getClipToOutline()Z",
            "setOutlineProvider(Landroid/view/ViewOutlineProvider;)V", "invalidateOutline()V", "requestApplyInsets()V", "isNestedScrollingEnabled()Z");
        add("android/view/ViewGroup", "isTransitionGroup()Z", "setTransitionGroup(Z)V");
        add("android/graphics/Canvas", "drawArc(FFFFFFZLandroid/graphics/Paint;)V", "drawOval(FFFFLandroid/graphics/Paint;)V",
            "drawRoundRect(FFFFFFLandroid/graphics/Paint;)V", "saveLayer(FFFFLandroid/graphics/Paint;)I",
            "saveLayer(Landroid/graphics/RectF;Landroid/graphics/Paint;)I", "saveLayerAlpha(FFFFI)I", "saveLayerAlpha(Landroid/graphics/RectF;I)I");
        add("android/graphics/Path", "isConvex()Z");
        add("android/graphics/PathMeasure", "getSegment(FFLandroid/graphics/Path;Z)Z");
        add("android/text/TextPaint", "getLetterSpacing()F", "setLetterSpacing(F)V", "setFontFeatureSettings(Ljava/lang/String;)V");
        add("android/content/res/Resources", "getDrawable(ILandroid/content/res/Resources$Theme;)Landroid/graphics/drawable/Drawable;");
        add("android/content/res/TypedArray", "getChangingConfigurations()I");
        add("android/widget/EdgeEffect", "onPull(FF)V", "setColor(I)V");
        add("android/view/InputDevice", "supportsSource(I)Z");
        add("java/util/Locale", "getScript()Ljava/lang/String;", "toLanguageTag()Ljava/lang/String;");
    }
    /** The class that is called has to be the one that declares it, or to really extend it: Compose has methods of its own with the same names. */
    static boolean takes(ClassContext context, String owner, String declared) {
        if (owner.equals(declared)) return true;
        if (!owner.startsWith("androidx/compose/")) return false;
        ClassData d = context.loadClassData(owner.replace('/', '.'));
        return d != null && d.getSuperClasses().contains(declared.replace('/', '.'));
    }

    @Override public boolean isInstrumentable(ClassData c) { return c.getClassName().startsWith("androidx.compose."); }
    @Override public ClassVisitor createClassVisitor(ClassContext context, ClassVisitor next) {
        String here = context.getCurrentClassData().getClassName();
        return new ClassVisitor(Opcodes.ASM9, next) {
            @Override public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
                boolean text = here.equals("androidx.compose.ui.text.android.TextLayout") && n.equals("paint") && d.equals("(Landroid/graphics/Canvas;)V");
                boolean layer = here.equals("androidx.compose.ui.platform.ViewLayer") && n.equals("dispatchDraw");
                boolean keyboard = here.endsWith("InputMethodManagerImpl") && (n.equals("showSoftInput") || n.equals("hideSoftInput"));
                boolean menu = here.equals("androidx.compose.ui.window.PopupLayoutHelperImpl");
                boolean outline = here.equals("androidx.compose.ui.platform.OutlineResolver") && n.startsWith("update-");
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(a, n, d, s, e)) {
                    @Override public void visitMaxs(int stack, int locals) { super.visitMaxs(text || layer || keyboard ? stack + 1 : stack, locals); }
                    @Override public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
                        String declared = op == Opcodes.INVOKEVIRTUAL ? CALLS.get(name + desc) : null;
                        if (text && owner.equals("android/text/Layout") && name.equals("draw")) {
                            super.visitVarInsn(Opcodes.ALOAD, 1); // the real canvas, next to Compose's wrapper of it
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/btbridge/old/Old", "draw", "(Landroid/text/Layout;Landroid/graphics/Canvas;Landroid/graphics/Canvas;)V", false);
                            return;
                        }
                        if (layer && owner.equals("android/graphics/Canvas") && name.equals("isHardwareAccelerated")) {
                            super.visitVarInsn(Opcodes.ALOAD, 0);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/btbridge/old/Old", "clipsByItself", "(Landroid/graphics/Canvas;Landroid/view/View;)Z", false);
                            return;
                        }
                        if (outline && owner.equals("kotlin/jvm/internal/Intrinsics") && name.equals("areEqual")) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/btbridge/old/Old", "sameOutline", desc, false);
                            return;
                        }
                        if (keyboard && owner.equals("androidx/core/view/SoftwareKeyboardControllerCompat")) {
                            super.visitVarInsn(Opcodes.ALOAD, 0);
                            super.visitFieldInsn(Opcodes.GETFIELD, here.replace('.', '/'), "view", "Landroid/view/View;");
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/btbridge/old/Old", name.equals("show") ? "showKeyboard" : "hideKeyboard", "(L" + owner + ";Landroid/view/View;)V", false);
                            return;
                        }
                        if (menu && name.equals("updateViewLayout")) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/btbridge/old/Old", "movePopup", "(Landroid/view/WindowManager;Landroid/view/View;Landroid/view/ViewGroup$LayoutParams;)V", false);
                            return;
                        }
                        // "super" to a method that an interface got in Android 7.0: 4.4 refuses the whole class because of it
                        if (op == Opcodes.INVOKESPECIAL && name.equals("getOrDefault") && desc.equals("(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"))
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/btbridge/old/Old", name, "(Ljava/util/Map;" + desc.substring(1), false);
                        else if (declared != null && takes(context, owner, declared))
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/btbridge/old/Old", name, "(L" + declared + ";" + desc.substring(1), false);
                        else super.visitMethodInsn(op, owner, name, desc, itf);
                    }
                };
            }
        };
    }
}
