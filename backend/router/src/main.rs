//! Loopback-only model router. Diagnostics are constant strings so that no
//! request, header or upstream data can reach a log.

mod config;
mod model;
mod proxy;
mod server;

use std::net::Ipv4Addr;
use std::process::ExitCode;
use std::sync::Arc;

use tokio::net::TcpListener;
use tokio::signal::unix::{SignalKind, signal};

#[tokio::main]
async fn main() -> ExitCode {
    std::panic::set_hook(Box::new(|_| eprintln!("veloride-router: internal error")));
    match run().await {
        Ok(()) => ExitCode::SUCCESS,
        Err(message) => {
            eprintln!("veloride-router: {message}");
            ExitCode::FAILURE
        }
    }
}

async fn run() -> Result<(), &'static str> {
    let config = config::Config::read(|name| std::env::var_os(name))?;
    let handler_error = "cannot install signal handler";
    let mut terminate = signal(SignalKind::terminate()).map_err(|_| handler_error)?;
    let mut interrupt = signal(SignalKind::interrupt()).map_err(|_| handler_error)?;
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, config.router))
        .await
        .map_err(|_| "cannot bind loopback listener")?;
    let router = Arc::new(proxy::Router::new(config.flash, config.nano));
    server::serve(listener, router, async move {
        tokio::select! {
            _ = terminate.recv() => {}
            _ = interrupt.recv() => {}
        }
    })
    .await;
    Ok(())
}
