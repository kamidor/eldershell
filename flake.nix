{
  description = "Development environment for the senior-friendly Android home screen";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs =
    { nixpkgs, ... }:
    let
      system = "x86_64-linux";

      pkgs = import nixpkgs {
        inherit system;
        config = {
          # The Android SDK and emulator are unfree; this only affects this flake.
          allowUnfree = true;
          android_sdk.accept_license = true;
        };
      };

      # Keep these in sync with the Gradle build (compileSdk, buildToolsVersion).
      buildToolsVersion = "36.0.0";
      # 35 = Android 15, which the target phone runs. 36 and 37.0 = the emulator images of
      # Android 16 and 17. 37.1 = compile SDK.
      platformVersions = [
        "35"
        "36"
        "37.0"
        "37.1"
      ];

      androidComposition = pkgs.androidenv.composeAndroidPackages {
        inherit platformVersions;
        buildToolsVersions = [ buildToolsVersion ];
        includeEmulator = true;
        includeSystemImages = true;
        # google_apis images allow `adb root` and `dpm set-device-owner` without a Google account.
        systemImageTypes = [ "google_apis" ];
        abiVersions = [ "x86_64" ];
        includeNDK = false;
        includeCmake = false;
      };

      androidSdk = androidComposition.androidsdk;
      jdk = pkgs.jdk17;
    in
    {
      devShells.${system}.default = pkgs.mkShell rec {
        packages = [
          androidSdk
          jdk
          # Only needed to generate the Gradle wrapper; builds use ./gradlew.
          pkgs.gradle_9
          # Checks scripts/*.sh and the git hooks (Gradle task checkScripts, part of ./gradlew check).
          pkgs.shellcheck
          # For the pre-commit hook (scripts/hooks/pre-commit), which checks staged Kotlin files without Gradle. Its
          # version should match `ktlint` in gradle/libs.versions.toml; the hook warns if it does not.
          pkgs.ktlint
          # GitHub's command line, for publishing a release (docs/updates.md, "Publishing a release").
          pkgs.gh
        ];

        JAVA_HOME = jdk.home;
        ANDROID_HOME = "${androidSdk}/libexec/android-sdk";

        # The aapt2 binary that the Android Gradle plugin downloads does not run on NixOS.
        GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${ANDROID_HOME}/build-tools/${buildToolsVersion}/aapt2";
      };

      formatter.${system} = pkgs.nixfmt;
    };
}
