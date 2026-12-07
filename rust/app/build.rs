fn main() {
    slint_build::compile("ui/main.slint").expect("Slint UI");
    // Android: a libc++ function Skia's prebuilt binaries need (see android-shim/).
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        cc::Build::new()
            .cpp(true)
            .cpp_link_stdlib(None)
            .flag("-std=c++17")
            .file("android-shim/hash_memory.cpp")
            .compile("kinostash_android_shim");
        println!("cargo:rerun-if-changed=android-shim/hash_memory.cpp");
    }
    // The program's icon on Windows (Explorer, taskbar, shortcuts).
    #[cfg(windows)]
    {
        let mut res = winresource::WindowsResource::new();
        res.set_icon("packaging/kinostash.ico");
        // The installer's version (0.x.y is packaged as 1.x.y). The file version must be above the
        // Kotlin app's Kinostash.exe (1.16.x), or Windows Installer keeps that one and the upgrade
        // ends up with no program at all.
        let v: Vec<u64> = env!("CARGO_PKG_VERSION")
            .split(['.', '-'])
            .take(3)
            .map(|p| p.parse().unwrap_or(0))
            .collect();
        let major = if v[0] == 0 { 1 } else { v[0] };
        let packed = (major << 48) | (v[1] << 32) | (v[2] << 16);
        res.set_version_info(winresource::VersionInfo::FILEVERSION, packed);
        res.set_version_info(winresource::VersionInfo::PRODUCTVERSION, packed);
        let text = format!("{major}.{}.{}", v[1], v[2]);
        res.set("FileVersion", &text);
        res.set("ProductVersion", &text);
        res.compile().expect("Windows resources");
    }
}
