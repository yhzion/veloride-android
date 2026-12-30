use std::pin::pin;
use std::sync::Arc;
use std::time::Duration;

use hyper::server::conn::http1;
use hyper::service::service_fn;
use hyper_util::rt::{TokioIo, TokioTimer};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{Semaphore, watch};
use tokio::task::JoinSet;
use tokio::time::{sleep, timeout};

use crate::proxy::{Router, handle};

/// Further connections wait in the listen backlog.
const MAX_CONNECTIONS: usize = 512;
const HEADER_TIMEOUT: Duration = Duration::from_secs(30);
/// Leaves margin to exit within 30 seconds of the signal.
const DRAIN: Duration = Duration::from_secs(29);

pub async fn serve(listener: TcpListener, router: Arc<Router>, shutdown: impl Future<Output = ()>) {
    let slots = Arc::new(Semaphore::new(MAX_CONNECTIONS));
    let (stop, stopped) = watch::channel(false);
    let mut connections = JoinSet::new();
    let mut shutdown = pin!(shutdown);
    loop {
        let next = async {
            let slot = slots.clone().acquire_owned().await;
            (slot, listener.accept().await)
        };
        tokio::select! {
            () = &mut shutdown => break,
            (slot, accepted) = next => match accepted {
                Ok((stream, _)) => {
                    let task = connection(stream, router.clone(), stopped.clone());
                    connections.spawn(async move {
                        task.await;
                        drop(slot);
                    });
                }
                Err(_) => sleep(Duration::from_millis(100)).await,
            },
        }
        while connections.try_join_next().is_some() {}
    }
    drop(listener);
    stop.send_replace(true);
    // Dropping the set afterwards aborts whatever did not drain in time.
    let _ = timeout(DRAIN, async {
        while connections.join_next().await.is_some() {}
    })
    .await;
}

async fn connection(stream: TcpStream, router: Arc<Router>, mut stopped: watch::Receiver<bool>) {
    if stream.set_nodelay(true).is_err() {
        return;
    }
    let service = service_fn(move |request| handle(router.clone(), request));
    // Half-close stays disabled: a client EOF drops the pending upstream work.
    let mut connection = pin!(
        http1::Builder::new()
            .timer(TokioTimer::new())
            .header_read_timeout(HEADER_TIMEOUT)
            .serve_connection(TokioIo::new(stream), service)
    );
    let stop = async {
        let _ = stopped.wait_for(|stop| *stop).await;
    };
    tokio::select! {
        _ = connection.as_mut() => return,
        () = stop => {}
    }
    connection.as_mut().graceful_shutdown();
    // Errors are dropped unlogged because they can describe request data.
    let _ = connection.await;
}

#[cfg(test)]
mod tests {
    use std::net::Ipv4Addr;

    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    use super::*;

    const WAIT: Duration = Duration::from_secs(5);

    async fn listen() -> (TcpListener, u16) {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await.unwrap();
        let port = listener.local_addr().unwrap().port();
        (listener, port)
    }

    async fn start(flash: u16) -> u16 {
        let (listener, port) = listen().await;
        let router = Arc::new(Router::new(flash, flash));
        tokio::spawn(serve(listener, router, std::future::pending()));
        port
    }

    async fn send(port: u16, request: &str) -> TcpStream {
        let mut client = TcpStream::connect((Ipv4Addr::LOCALHOST, port))
            .await
            .unwrap();
        client.write_all(request.as_bytes()).await.unwrap();
        client
    }

    async fn read_until(stream: &mut TcpStream, end: &str) -> String {
        let mut data = Vec::new();
        timeout(WAIT, async {
            while !String::from_utf8_lossy(&data).contains(end) {
                let mut chunk = [0; 1024];
                let count = stream.read(&mut chunk).await.unwrap();
                assert_ne!(count, 0);
                data.extend_from_slice(&chunk[..count]);
            }
        })
        .await
        .unwrap();
        String::from_utf8(data).unwrap()
    }

    #[tokio::test]
    async fn unavailable_upstream_is_empty_502() {
        let (closed, flash) = listen().await;
        let port = start(flash).await;
        drop(closed);
        let mut client = send(port, "GET /v1/models?x=1 HTTP/1.1\r\nHost: a\r\n\r\n").await;
        let response = read_until(&mut client, "\r\n\r\n").await;
        assert!(response.starts_with("HTTP/1.1 502"));
        assert!(response.contains("content-length: 0\r\n"));
    }

    #[tokio::test]
    async fn declared_oversize_is_refused_before_the_body() {
        let port = start(1).await;
        let request = "POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 134217729\r\n\r\n";
        let mut client = send(port, request).await;
        let response = read_until(&mut client, "\r\n\r\n").await;
        assert!(response.starts_with("HTTP/1.1 413"));
    }

    #[tokio::test]
    async fn chunked_post_is_reframed_with_fixed_host() {
        let (upstream, flash) = listen().await;
        let port = start(flash).await;
        let request = "POST /p?q=1 HTTP/1.1\r\nHost: other\r\nConnection: x-hop\r\n\
             X-Hop: 1\r\nTransfer-Encoding: chunked\r\n\r\n\
             16\r\n{\"model\":\"dmvm-flash\"}\r\n0\r\n\r\n";
        let _client = send(port, request).await;
        let (mut server, _) = timeout(WAIT, upstream.accept()).await.unwrap().unwrap();
        let seen = read_until(&mut server, "{\"model\":\"dmvm-flash\"}").await;
        assert!(seen.starts_with("POST /p?q=1 HTTP/1.1\r\n"));
        assert!(seen.contains(&format!("host: 127.0.0.1:{flash}\r\n")));
        assert!(seen.contains("content-length: 22\r\n"));
        assert!(!seen.contains("x-hop"));
        assert!(!seen.contains("transfer-encoding"));
    }

    #[tokio::test]
    async fn disconnect_before_first_byte_closes_upstream() {
        let (upstream, flash) = listen().await;
        let port = start(flash).await;
        let client = send(port, "GET /wait HTTP/1.1\r\nHost: a\r\n\r\n").await;
        let (mut server, _) = timeout(WAIT, upstream.accept()).await.unwrap().unwrap();
        read_until(&mut server, "\r\n\r\n").await;
        drop(client);
        let count = timeout(WAIT, server.read(&mut [0; 1])).await.unwrap();
        assert_eq!(count.unwrap_or(0), 0);
    }

    #[tokio::test]
    async fn truncated_stream_stays_incomplete() {
        let (upstream, flash) = listen().await;
        let port = start(flash).await;
        let mut client = send(port, "GET /s HTTP/1.1\r\nHost: a\r\n\r\n").await;
        let (mut server, _) = timeout(WAIT, upstream.accept()).await.unwrap().unwrap();
        read_until(&mut server, "\r\n\r\n").await;
        let head = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n4\r\ndata\r\n";
        server.write_all(head.as_bytes()).await.unwrap();
        read_until(&mut client, "data").await;
        drop(server);
        let mut rest = Vec::new();
        let _ = timeout(WAIT, client.read_to_end(&mut rest)).await.unwrap();
        assert!(!String::from_utf8_lossy(&rest).contains("0\r\n\r\n"));
    }
}
