//! veloride-speech: loopback speech-to-text over an in-process faster_whisper.

mod http;
mod python;

use std::fs::File;
use std::io::Write;
use std::net::Ipv4Addr;
use std::os::fd::AsFd;
use std::path::Path;
use std::sync::OnceLock;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use tokio::net::TcpListener;
use tokio::signal::unix::{SignalKind, signal};
use tokio::sync::{mpsc, oneshot, watch};
use veloride_speech::policy;

/// Leaves room to be gone within 30 s of the signal.
const DRAIN_LIMIT: Duration = Duration::from_secs(28);

struct Config {
    port: u16,
    model: python::Settings,
}

/// The stderr of the process once fd 2 itself leads nowhere.
static LOG: OnceLock<File> = OnceLock::new();

fn keep_log() -> std::io::Result<()> {
    let copy = std::io::stderr().as_fd().try_clone_to_owned()?;
    let _ = LOG.set(copy.into());
    Ok(())
}

/// Fixed messages only: no inputs, paths or error texts.
fn log(message: &str) {
    let _ = match LOG.get() {
        Some(mut file) => writeln!(file, "veloride-speech: {message}"),
        None => writeln!(std::io::stderr(), "veloride-speech: {message}"),
    };
}

fn variable(name: &str, default: &str) -> Result<String, &'static str> {
    match std::env::var(name) {
        Ok(value) => Ok(value),
        Err(std::env::VarError::NotPresent) => Ok(default.to_owned()),
        Err(std::env::VarError::NotUnicode(_)) => Err("a setting is not valid Unicode"),
    }
}

fn configure() -> Result<Config, &'static str> {
    let port: u16 = variable("VELORIDE_SPEECH_PORT", "8130")?
        .parse()
        .map_err(|_| "VELORIDE_SPEECH_PORT is invalid")?;
    let model_dir = variable("VELODY_WHISPER_DIR", "")?;
    // Anything but a directory would be taken for a model name and downloaded.
    if model_dir.is_empty() || !Path::new(&model_dir).is_dir() {
        return Err("VELODY_WHISPER_DIR must name the local model directory");
    }
    let places = policy::places(
        &variable("VELODY_WHISPER_DEVICE", "cuda")?,
        &variable("VELODY_WHISPER_COMPUTE", "float16")?,
    )
    .ok_or("VELODY_WHISPER_DEVICE is invalid")?;
    let threads: u32 = variable("VELODY_WHISPER_THREADS", "16")?
        .trim()
        .parse()
        .map_err(|_| "VELODY_WHISPER_THREADS is invalid")?;
    Ok(Config {
        port,
        model: python::Settings {
            model_dir,
            places,
            threads,
        },
    })
}

fn main() {
    // The default hook prints panic messages, which can quote inputs.
    std::panic::set_hook(Box::new(|_| log("internal failure")));
    let config = match configure() {
        Ok(config) => config,
        Err(message) => {
            log(message);
            std::process::exit(1);
        }
    };
    let Ok(runtime) = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        // Decoding calls into Python on these threads.
        .thread_stack_size(8 * 1024 * 1024)
        .build()
    else {
        log("could not start the runtime");
        std::process::exit(1);
    };
    let code = match runtime.block_on(run(config)) {
        Ok(()) => 0,
        Err(message) => {
            log(message);
            1
        }
    };
    // Before the runtime is dropped, which would wait for blocking work.
    python::exit(code);
}

async fn run(config: Config) -> Result<(), &'static str> {
    // Before Python is loaded, so that it does not take SIGINT for itself.
    let mut terminate = signal(SignalKind::terminate()).map_err(|_| "no signal handling")?;
    let mut interrupt = signal(SignalKind::interrupt()).map_err(|_| "no signal handling")?;
    // Bound before warmup so that early clients queue instead of being refused.
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, config.port))
        .await
        .map_err(|_| "could not bind the loopback port")?;

    let (stop, mut stopping) = watch::channel(false);
    tokio::spawn(async move {
        tokio::select! {
            _ = terminate.recv() => {}
            _ = interrupt.recv() => {}
        }
        // A plain thread: it works whatever the runtime or native code is doing.
        std::thread::spawn(|| {
            std::thread::sleep(DRAIN_LIMIT);
            log("drain limit reached");
            python::exit(0);
        });
        let _ = stop.send(true);
    });

    let (jobs, queue) = mpsc::channel(http::MAX_PENDING);
    let (ready, warmed_up) = oneshot::channel();
    let settings = config.model;
    std::thread::Builder::new()
        .name("recognizer".to_owned())
        .stack_size(16 * 1024 * 1024)
        .spawn(move || {
            let Some((model, runtime)) = python::load(&settings) else {
                return;
            };
            let loaded_at = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map_or(0.0, |age| age.as_secs_f64());
            if ready.send((runtime, loaded_at)).is_ok() {
                http::recognize(&model, queue);
            }
        })
        .map_err(|_| "could not start the recognizer")?;

    let (runtime, loaded_at) = tokio::select! {
        biased;
        _ = stopping.wait_for(|stop| *stop) => return Ok(()),
        loaded = warmed_up => loaded.map_err(|_| "could not load Whisper on any device")?,
    };
    log(&format!("ready (stt={runtime})"));
    axum::serve(listener, http::router(runtime, loaded_at, jobs))
        .with_graceful_shutdown(async move {
            let _ = stopping.wait_for(|stop| *stop).await;
        })
        .await
        .map_err(|_| "server failed")
}
