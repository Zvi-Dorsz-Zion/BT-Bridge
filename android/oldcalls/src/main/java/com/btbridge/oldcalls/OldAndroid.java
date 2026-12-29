package com.btbridge.oldcalls;

import com.android.build.api.artifact.ScopedArtifact;
import com.android.build.api.instrumentation.FramesComputationMode;
import com.android.build.api.instrumentation.InstrumentationScope;
import com.android.build.api.variant.ApplicationAndroidComponentsExtension;
import com.android.build.api.variant.ScopedArtifacts;
import kotlin.Unit;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.tasks.TaskProvider;

/**
 * Lets the app, which is written with Compose, run on Android 4.4 too:
 * calls that don't exist there go through com.btbridge.old.Old ({@link OldCalls}), and classes that don't exist there are put in
 * assets/old.dex ({@link OldClasses}), which only 4.4 loads (com.btbridge.old.OldClasses).
 */
public class OldAndroid implements Plugin<Project> {
    @Override public void apply(Project project) {
        project.getPlugins().withId("com.android.application", p -> {
            ApplicationAndroidComponentsExtension android = project.getExtensions().getByType(ApplicationAndroidComponentsExtension.class);
            android.onVariants(android.selector().all(), variant -> {
                variant.getInstrumentation().transformClassesWith(OldCalls.class, InstrumentationScope.ALL, x -> Unit.INSTANCE);
                variant.getInstrumentation().setAsmFramesComputationMode(FramesComputationMode.COPY_FRAMES);
                String name = variant.getName();
                TaskProvider<OldClasses> make = project.getTasks().register("make" + Character.toUpperCase(name.charAt(0)) + name.substring(1) + "OldClasses", OldClasses.class, t -> {
                    t.getStubs().from(project.fileTree(project.getRootProject().file("oldcalls/stubs")));
                    t.getAndroid().set(android.getSdkComponents().getBootClasspath());
                });
                variant.getArtifacts().forScope(ScopedArtifacts.Scope.ALL).use(make).toGet(ScopedArtifact.CLASSES.INSTANCE, OldClasses::getJars, OldClasses::getDirs);
                variant.getSources().getAssets().addGeneratedSourceDirectory(make, OldClasses::getOut);
            });
        });
    }
}
