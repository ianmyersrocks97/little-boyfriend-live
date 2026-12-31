import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

plugins { id("com.android.application") }

/** Stream-key hygiene: reroute android.util.Log calls in RootEncoder (com.pedro.*) to no-op NoLog. */
abstract class NoLogFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
  override fun isInstrumentable(classData: ClassData) = classData.className.startsWith("com.pedro.")
  override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
    object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
      override fun visitMethod(access: Int, name: String?, desc: String?, sig: String?, ex: Array<out String>?): MethodVisitor =
        object : MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, desc, sig, ex)) {
          override fun visitMethodInsn(op: Int, owner: String, n: String, d: String, itf: Boolean) {
            val swap = op == Opcodes.INVOKESTATIC && owner == "android/util/Log" &&
              n in setOf("v", "d", "i", "w", "e", "wtf", "println")
            super.visitMethodInsn(op, if (swap) "com/mominc/lbf/NoLog" else owner, n, d, itf)
          }
        }
    }
}

androidComponents {
  onVariants { v -> v.instrumentation.transformClassesWith(NoLogFactory::class.java, InstrumentationScope.ALL) {} }
}

// Site distribution and the updater always use the universal artifact.
// Opt-in only for local inspection with -PverifyLiveArm64=true assembleArm64Candidate.
val verifyArm64 = providers.gradleProperty("verifyLiveArm64").orNull == "true"
val universalAbis = listOf("arm64-v8a", "x86_64")
android {
  namespace = "com.mominc.lbf"
  compileSdk = 37
  ndkVersion = "29.0.14206865"
  defaultConfig {
    applicationId = "com.mominc.littleboyfriend"
    minSdk = 29
    targetSdk = 37
    versionCode = 17
    versionName = "0.16.0"
    // ABI filters merge across scopes. Avoid inheriting x86_64 in the local candidate.
    if (!verifyArm64) ndk { abiFilters += universalAbis }
  }
  externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.31.6" } }
  buildTypes {
    release {
      // R8 strips android.util.Log everywhere (RootEncoder logs the stream key). See proguard-rules.pro.
      isMinifyEnabled = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Release signing: see docs/BUILD.md (keystore lives outside the repo).
    }
    if (verifyArm64) {
      getByName("debug").ndk { abiFilters += universalAbis }
      getByName("release").ndk { abiFilters += universalAbis }
      create("arm64Candidate") {
        initWith(getByName("release"))
        matchingFallbacks += "release"
        ndk {
          abiFilters.clear()
          abiFilters += "arm64-v8a"
        }
      }
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

dependencies {
  // Pinned: RootEncoder 2.8.1 == git cca548ab7942ab50d34dede272d5da90d46c6b67 (Apache-2.0)
  implementation("com.github.pedroSG94.RootEncoder:library:2.8.1")
  // Media3 Transformer: post-record speed export (pitch-preserving). Pinned together.
  implementation("androidx.media3:media3-transformer:1.8.0")
  implementation("androidx.media3:media3-effect:1.8.0")
  implementation("androidx.media3:media3-common:1.8.0")
  implementation("androidx.core:core:1.8.0") // WindowInsetsCompat (already in the dependency graph; now explicit)
  // Pinned: ONNX Runtime Android 1.28.0 (MIT) -- local surround generation (MI-GAN). Full build, arm64-v8a + x86_64 only via abiFilters.
  implementation("com.microsoft.onnxruntime:onnxruntime-android:1.28.0")
  // Pinned: ARCore 1.57.0 (Google Maven; ARCore Additional Terms of Service) -- optional depth/pose camera behind the miniaturePerspective kill switch.
  implementation("com.google.ar:core:1.57.0")
  testImplementation("junit:junit:4.13.2")
  testImplementation("org.json:json:20231013") // real org.json for JVM unit tests (android.jar stubs it)
}
