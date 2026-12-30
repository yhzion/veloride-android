//! The HTTP surface and admission: what may wait for the model, and how much.

use std::sync::Arc;
use std::time::{Duration, Instant};

use axum::Router;
use axum::body::to_bytes;
use axum::extract::{Request, State};
use axum::http::header::{CONNECTION, CONTENT_LENGTH, CONTENT_TYPE, TRANSFER_ENCODING};
use axum::http::{Method, StatusCode};
use axum::response::{IntoResponse, Response};
use serde_json::{Value, json};
use tokio::sync::{Semaphore, mpsc, oneshot};
use veloride_speech::policy::{self, MAX_BODY};

use crate::python::{self, Model, Samples};

/// Transcription requests in flight; more are refused.
pub const MAX_PENDING: usize = 32;
/// Body bytes held at once; more wait.
const BODY_BUDGET: usize = 3 * MAX_BODY;
/// Bodies being parsed and decoded at once.
const DECODERS: usize = 2;
/// A stalled upload must not keep its share of the budget.
const BODY_TIMEOUT: Duration = Duration::from_secs(15);
const STT_MODEL_NAME: &str = "faster-whisper-large-v3-turbo";

/// One decoded request waiting for the model.
pub struct Job {
    samples: Samples,
    words: Option<Vec<u8>>,
    since: Instant,
    reply: oneshot::Sender<Option<Value>>,
}

/// Runs on the one thread that owns the model, which serializes recognition.
pub fn recognize(model: &Model, mut jobs: mpsc::Receiver<Job>) {
    while let Some(job) = jobs.blocking_recv() {
        // The client has gone while the request was queued.
        if job.reply.is_closed() {
            continue;
        }
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            model.transcribe(&job.samples, job.words.as_deref(), job.since)
        }));
        let _ = job.reply.send(result.ok().flatten());
    }
}

struct App {
    runtime: String,
    loaded_at: f64,
    jobs: mpsc::Sender<Job>,
    pending: Semaphore,
    budget: Arc<Semaphore>,
    decoders: Arc<Semaphore>,
}

pub fn router(runtime: String, loaded_at: f64, jobs: mpsc::Sender<Job>) -> Router {
    let app = App {
        runtime,
        loaded_at,
        jobs,
        pending: Semaphore::new(MAX_PENDING),
        budget: Arc::new(Semaphore::new(BODY_BUDGET)),
        decoders: Arc::new(Semaphore::new(DECODERS)),
    };
    Router::new().fallback(handle).with_state(Arc::new(app))
}

async fn handle(State(app): State<Arc<App>>, request: Request) -> Response {
    // The whole request target: a query or an absolute form is another path.
    let target = request.uri().to_string();
    match (request.method(), target.as_str()) {
        (&Method::GET, "/health") => reply(
            StatusCode::OK,
            json!({
                "ok": true,
                "stt_model": STT_MODEL_NAME,
                "whisper_runtime": app.runtime,
                "loaded_at": app.loaded_at,
            }),
        ),
        (&Method::POST, "/transcribe") => match transcribe(&app, request).await {
            Some(body) => reply(StatusCode::OK, body),
            None => failure(StatusCode::INTERNAL_SERVER_ERROR, "transcription failed"),
        },
        (&Method::GET | &Method::POST, _) => failure(StatusCode::NOT_FOUND, "not found"),
        _ => failure(StatusCode::NOT_IMPLEMENTED, "unsupported method"),
    }
}

async fn transcribe(app: &App, request: Request) -> Option<Value> {
    let headers = request.headers();
    if headers.contains_key(TRANSFER_ENCODING) {
        return None;
    }
    let length: usize = headers.get(CONTENT_LENGTH)?.to_str().ok()?.parse().ok()?;
    if length == 0 || length > MAX_BODY {
        return None;
    }
    let _pending = app.pending.try_acquire().ok()?;
    let budget = app
        .budget
        .clone()
        .acquire_many_owned(u32::try_from(length).ok()?)
        .await
        .ok()?;
    let body = tokio::time::timeout(BODY_TIMEOUT, to_bytes(request.into_body(), length))
        .await
        .ok()?
        .ok()?;
    let slot = app.decoders.clone().acquire_owned().await.ok()?;
    // The permits go with the work: it goes on even if the client leaves.
    let (samples, words) = tokio::task::spawn_blocking(move || {
        let _held = (slot, budget);
        let parsed = policy::parse_body(&body)?;
        drop(body);
        Some((python::decode(&parsed.audio)?, parsed.words))
    })
    .await
    .ok()??;

    let duration = samples.duration;
    let (sender, result) = oneshot::channel();
    let job = Job {
        samples,
        words,
        since: Instant::now(),
        reply: sender,
    };
    app.jobs.send(job).await.ok()?;
    let mut body = result.await.ok()??;
    body["ok"] = json!(true);
    body["model"] = json!(STT_MODEL_NAME);
    body["duration_s"] = json!(policy::round3(duration));
    Some(body)
}

fn failure(status: StatusCode, error: &'static str) -> Response {
    reply(status, json!({"ok": false, "error": error}))
}

fn reply(status: StatusCode, body: Value) -> Response {
    let headers = [
        (CONTENT_TYPE, "application/json; charset=utf-8"),
        // As the incumbent did; an unread request body is never reused either.
        (CONNECTION, "close"),
    ];
    (status, headers, body.to_string()).into_response()
}
