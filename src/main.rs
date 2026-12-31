// SPDX-License-Identifier: MIT
mod cli;
mod store;
mod sync;
mod theme;
mod ui;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.first().map(String::as_str) == Some("--cli") {
        std::process::exit(cli::run(&args[1..]));
    }
    let mut start_date = None;
    let mut i = 0;
    while i < args.len() {
        if args[i] == "--date" && i + 1 < args.len() {
            start_date = Some(args[i + 1].clone());
            i += 2;
        } else {
            i += 1;
        }
    }
    ui::launch(start_date);
}
