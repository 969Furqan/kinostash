fn main() {
    slint_build::compile("ui/main.slint").expect("Slint UI");
    // The program's icon on Windows (Explorer, taskbar, shortcuts).
    #[cfg(windows)]
    {
        let mut res = winresource::WindowsResource::new();
        res.set_icon("packaging/kinostash.ico");
        res.compile().expect("Windows resources");
    }
}
