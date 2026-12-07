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
        res.compile().expect("Windows resources");
    }
}
