use std::convert::Infallible;
use std::net::Ipv4Addr;
use std::pin::Pin;
use std::sync::Arc;
use std::task::{Context, Poll};
use std::time::Duration;

use bytes::Bytes;
use http_body_util::{BodyExt, Either, Full};
use hyper::body::{Body, Frame, Incoming, SizeHint};
use hyper::header::{
    CONNECTION, CONTENT_LENGTH, CONTENT_TYPE, HOST, HeaderMap, HeaderName, HeaderValue,
    TRANSFER_ENCODING,
};
use hyper::{Method, Request, Response, StatusCode, Uri, Version};
use hyper_util::rt::TokioIo;
use tokio::net::TcpStream;
use tokio::sync::{OwnedSemaphorePermit, Semaphore};
use tokio::task::AbortHandle;
use tokio::time::{Sleep, timeout};

use crate::model::{Model, Reject, classify};

const MAX_BODY: usize = 128 * 1024 * 1024;
/// Shared by all buffered request bodies.
const BUFFER_BUDGET: usize = 4 * MAX_BODY;
/// Longest wait for the next piece of a client's request body.
const READ_IDLE: Duration = Duration::from_secs(30);
/// Longest time to receive a whole buffered body.
const READ_TOTAL: Duration = Duration::from_secs(300);

const MODELS: &str = concat!(
    r#"{"object":"list","data":["#,
    r#"{"id":"dmvm-flash","object":"model","owned_by":"local"},"#,
    r#"{"id":"dmvm-nano","object":"model","owned_by":"local"}]}"#
);

type BoxError = Box<dyn std::error::Error + Send + Sync>;
pub type ProxyBody = Either<Full<Bytes>, Relay>;

pub struct Router {
    flash: u16,
    nano: u16,
    budget: Arc<Semaphore>,
}

impl Router {
    pub fn new(flash: u16, nano: u16) -> Self {
        Self {
            flash,
            nano,
            budget: Arc::new(Semaphore::new(BUFFER_BUDGET)),
        }
    }
}

pub async fn handle(
    router: Arc<Router>,
    request: Request<Incoming>,
) -> Result<Response<ProxyBody>, Infallible> {
    Ok(route(&router, request).await)
}

async fn route(router: &Router, request: Request<Incoming>) -> Response<ProxyBody> {
    if request.method() == Method::CONNECT {
        return reply(StatusCode::METHOD_NOT_ALLOWED, "");
    }
    let uri = request.uri();
    if request.method() == Method::GET
        && uri.authority().is_none()
        && uri.path() == "/v1/models"
        && uri.query().is_none()
    {
        let mut response = reply(StatusCode::OK, MODELS);
        let json = HeaderValue::from_static("application/json");
        response.headers_mut().insert(CONTENT_TYPE, json);
        return response;
    }

    let (mut parts, incoming) = request.into_parts();
    strip_hop_headers(&mut parts.headers);
    let (port, body) = if parts.method == Method::POST {
        let body = match buffer(incoming, &router.budget).await {
            Ok(body) => body,
            Err(status) => {
                let mut response = reply(status, "");
                let close = HeaderValue::from_static("close");
                response.headers_mut().insert(CONNECTION, close);
                return response;
            }
        };
        let port = match classify(&body) {
            Ok(Model::Flash) => router.flash,
            Ok(Model::Nano) => router.nano,
            Err(Reject::Invalid) => return reply(StatusCode::BAD_REQUEST, "Invalid JSON"),
            Err(Reject::Unknown) => return reply(StatusCode::NOT_FOUND, "Unknown model"),
        };
        let length = HeaderValue::from(body.len());
        parts.headers.insert(CONTENT_LENGTH, length);
        (port, Either::Left(Full::new(body)))
    } else {
        if incoming.size_hint().exact().is_none() {
            // hyper would otherwise drop an unsized GET body.
            parts.headers.remove(CONTENT_LENGTH);
            let chunked = HeaderValue::from_static("chunked");
            parts.headers.insert(TRANSFER_ENCODING, chunked);
        }
        let relay = Relay::new(incoming, Some(READ_IDLE), None);
        (router.flash, Either::Right(relay))
    };
    forward(port, Request::from_parts(parts, body))
        .await
        .unwrap_or_else(|_| reply(StatusCode::BAD_GATEWAY, ""))
}

fn reply(status: StatusCode, body: &'static str) -> Response<ProxyBody> {
    let body = Full::new(Bytes::from_static(body.as_bytes()));
    let mut response = Response::new(Either::Left(body));
    *response.status_mut() = status;
    response
}

/// A buffered body that returns its budget when the last reference is dropped,
/// normally once it has been written upstream and not after the response.
struct Buffered {
    data: Vec<u8>,
    _permit: OwnedSemaphorePermit,
}

impl AsRef<[u8]> for Buffered {
    fn as_ref(&self) -> &[u8] {
        &self.data
    }
}

/// Declared lengths wait for budget before reading. Unsized bodies reserve as
/// they grow and fail instead of waiting, so partial holders cannot deadlock.
async fn buffer(mut incoming: Incoming, budget: &Arc<Semaphore>) -> Result<Bytes, StatusCode> {
    let busy = StatusCode::SERVICE_UNAVAILABLE;
    let too_large = StatusCode::PAYLOAD_TOO_LARGE;
    let declared = incoming.size_hint().exact();
    let reserve = u32::try_from(declared.unwrap_or(0)).map_err(|_| too_large)?;
    if reserve as usize > MAX_BODY {
        return Err(too_large);
    }
    let mut permit = budget
        .clone()
        .acquire_many_owned(reserve)
        .await
        .map_err(|_| busy)?;
    let mut data = Vec::with_capacity(reserve as usize);
    let read = async {
        while let Some(frame) = timeout(READ_IDLE, incoming.frame())
            .await
            .map_err(|_| StatusCode::REQUEST_TIMEOUT)?
        {
            let frame = frame.map_err(|_| StatusCode::BAD_REQUEST)?;
            let Ok(chunk) = frame.into_data() else {
                continue;
            };
            if chunk.len() > MAX_BODY - data.len() {
                return Err(too_large);
            }
            if declared.is_none() {
                let size = u32::try_from(chunk.len()).map_err(|_| too_large)?;
                let more = budget.clone().try_acquire_many_owned(size);
                permit.merge(more.map_err(|_| busy)?);
            }
            data.extend_from_slice(&chunk);
        }
        Ok::<(), StatusCode>(())
    };
    timeout(READ_TOTAL, read)
        .await
        .map_err(|_| StatusCode::REQUEST_TIMEOUT)??;
    Ok(Bytes::from_owner(Buffered {
        data,
        _permit: permit,
    }))
}

/// One connection per request: nothing is pooled, so nothing is ever retried.
async fn forward(
    port: u16,
    mut request: Request<ProxyBody>,
) -> Result<Response<ProxyBody>, BoxError> {
    let stream = TcpStream::connect((Ipv4Addr::LOCALHOST, port)).await?;
    stream.set_nodelay(true)?;
    let (mut sender, connection) =
        hyper::client::conn::http1::handshake(TokioIo::new(stream)).await?;
    // Dropping the guard closes the upstream socket, which cancels its work.
    let guard = AbortOnDrop(tokio::spawn(connection).abort_handle());

    let host = format!("{}:{port}", Ipv4Addr::LOCALHOST);
    request
        .headers_mut()
        .insert(HOST, HeaderValue::try_from(host)?);
    *request.uri_mut() = match request.uri().path_and_query() {
        Some(target) => Uri::from(target.clone()),
        None => Uri::from_static("/"),
    };
    *request.version_mut() = Version::HTTP_11;

    let mut response = sender.send_request(request).await?;
    if response.status() == StatusCode::SWITCHING_PROTOCOLS {
        return Err("unexpected protocol switch".into());
    }
    strip_hop_headers(response.headers_mut());
    *response.version_mut() = Version::HTTP_11;
    Ok(response.map(|incoming| Either::Right(Relay::new(incoming, None, Some(guard)))))
}

fn strip_hop_headers(headers: &mut HeaderMap) {
    let nominated: Vec<HeaderName> = headers
        .get_all(CONNECTION)
        .iter()
        .flat_map(|value| value.as_bytes().split(|byte| *byte == b','))
        .filter_map(|name| HeaderName::from_bytes(name.trim_ascii()).ok())
        .collect();
    for name in nominated {
        headers.remove(name);
    }
    for name in [
        "connection",
        "keep-alive",
        "proxy-authenticate",
        "proxy-authorization",
        "proxy-connection",
        "te",
        "trailer",
        "transfer-encoding",
        "upgrade",
    ] {
        headers.remove(name);
    }
}

struct AbortOnDrop(AbortHandle);

impl Drop for AbortOnDrop {
    fn drop(&mut self) {
        self.0.abort();
    }
}

/// Streams data frames as they arrive and discards trailers. An error leaves
/// the outgoing message unterminated, so truncation stays detectable.
pub struct Relay {
    inner: Incoming,
    idle: Option<Duration>,
    sleep: Option<Pin<Box<Sleep>>>,
    _guard: Option<AbortOnDrop>,
}

impl Relay {
    fn new(inner: Incoming, idle: Option<Duration>, guard: Option<AbortOnDrop>) -> Self {
        Self {
            inner,
            idle,
            sleep: None,
            _guard: guard,
        }
    }
}

impl Body for Relay {
    type Data = Bytes;
    type Error = BoxError;

    fn poll_frame(
        mut self: Pin<&mut Self>,
        context: &mut Context<'_>,
    ) -> Poll<Option<Result<Frame<Bytes>, BoxError>>> {
        loop {
            match Pin::new(&mut self.inner).poll_frame(context) {
                Poll::Ready(frame) => {
                    self.sleep = None;
                    match frame {
                        Some(Ok(frame)) if !frame.is_data() => continue,
                        other => {
                            return Poll::Ready(other.map(|result| result.map_err(Into::into)));
                        }
                    }
                }
                Poll::Pending => {
                    // Only time spent waiting on the sender counts as idle.
                    let Some(limit) = self.idle else {
                        return Poll::Pending;
                    };
                    let sleep = self
                        .sleep
                        .get_or_insert_with(|| Box::pin(tokio::time::sleep(limit)));
                    return sleep
                        .as_mut()
                        .poll(context)
                        .map(|()| Some(Err("read timed out".into())));
                }
            }
        }
    }

    fn is_end_stream(&self) -> bool {
        self.inner.is_end_stream()
    }

    fn size_hint(&self) -> SizeHint {
        self.inner.size_hint()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn removes_hop_headers_and_every_nominee() {
        let mut headers = HeaderMap::new();
        for (name, value) in [
            ("connection", "close, X-One"),
            ("connection", "x-two"),
            ("x-one", "1"),
            ("x-two", "2"),
            ("keep-alive", "1"),
            ("proxy-authorization", "1"),
            ("te", "trailers"),
            ("upgrade", "1"),
            ("authorization", "kept"),
        ] {
            headers.append(name, HeaderValue::from_static(value));
        }
        strip_hop_headers(&mut headers);
        assert_eq!(headers.len(), 1);
        assert_eq!(headers["authorization"], "kept");
    }
}
