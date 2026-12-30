// HTTP through the app's node, for the model server.
package main

//#include <stdlib.h>
import "C"

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/http"
	"net/netip"
	"sync"
	"time"
	"unsafe"

	"tailscale.com/net/tsaddr"
	"tailscale.com/tsnet"
)

const maxAnswer = 8 << 20

var errOutside = errors.New("not on the tailnet")

// newClient keeps connections open between requests and reaches devices of the tailnet only:
// tsnet would dial any other address over the open network, with the API key in the request.
func newClient(s *tsnet.Server) *http.Client {
	return &http.Client{
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
		Transport: &http.Transport{
			IdleConnTimeout: 5 * time.Minute,
			DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
				c, err := s.Dial(ctx, network, addr)
				if err != nil {
					return nil, err
				}
				if at, err := netip.ParseAddrPort(c.RemoteAddr().String()); err != nil || !tsaddr.IsTailscaleIP(at.Addr().Unmap()) {
					c.Close()
					return nil, errOutside
				}
				return c, nil
			},
		},
	}
}

// The requests that can be cancelled, by handle, from reservation to release. The lock is for the
// map alone, so that a cancel waits for no request.
var (
	pendingMu  sync.Mutex
	pending    = map[int64]pendingCall{}
	lastHandle int64
)

type pendingCall struct {
	ctx    context.Context
	cancel context.CancelFunc
}

func reserveCall() int64 {
	ctx, cancel := context.WithCancel(context.Background())
	pendingMu.Lock()
	defer pendingMu.Unlock()
	lastHandle++
	pending[lastHandle] = pendingCall{ctx, cancel}
	return lastHandle
}

// cancelCall ends the request of a handle, also one that has not begun. For a released handle it does
// nothing and keeps nothing: no handle is used twice.
func cancelCall(handle int64) {
	pendingMu.Lock()
	call, ok := pending[handle]
	pendingMu.Unlock()
	if ok {
		call.cancel()
	}
}

func releaseCall(handle int64) {
	pendingMu.Lock()
	call, ok := pending[handle]
	delete(pending, handle)
	pendingMu.Unlock()
	if ok {
		call.cancel()
	}
}

// callContext is what the request of a handle runs in. 0 is for one that nobody cancels.
func callContext(handle int64) context.Context {
	if handle == 0 {
		return context.Background()
	}
	pendingMu.Lock()
	defer pendingMu.Unlock()
	if call, ok := pending[handle]; ok {
		return call.ctx
	}
	// Released: nothing is sent under it any more.
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	return ctx
}

// roundTrip is one request under a handle. Status 0 means there was no answer, and the body says why.
func roundTrip(handle int64, c *http.Client, url, key string, body []byte, limit time.Duration) (int, []byte) {
	ctx := callContext(handle)
	status, answer, err := fetchIn(ctx, c, url, key, body, limit)
	switch {
	case err == nil:
		return status, answer
	case ctx.Err() != nil:
		return 0, []byte("cancelled")
	default:
		return 0, []byte(reason(err))
	}
}

// tailnet_reserve gives a handle for one tailnet_http, which tailnet_cancel can end from any thread.
// The caller releases every handle, whether or not it was used.
//
//export tailnet_reserve
func tailnet_reserve() C.longlong { return C.longlong(reserveCall()) }

//export tailnet_cancel
func tailnet_cancel(handle C.longlong) { cancelCall(int64(handle)) }

//export tailnet_release
func tailnet_release(handle C.longlong) { releaseCall(int64(handle)) }

// tailnet_http sends one request: POST when there is a body, else GET. handle is a reserved one, or 0.
// The answer is malloc'd, *size bytes long and freed by the caller: the HTTP status as four
// big-endian bytes, then the body. Status 0 means there was no answer, and the body says why.
//
//export tailnet_http
func tailnet_http(handle C.longlong, url, key *C.char, body unsafe.Pointer, bodySize, timeoutMs C.int, size *C.int) unsafe.Pointer {
	mu.Lock()
	c := client
	mu.Unlock()
	status, answer := 0, []byte("offline")
	if c != nil {
		status, answer = roundTrip(int64(handle), c, C.GoString(url), C.GoString(key), C.GoBytes(body, bodySize), time.Duration(timeoutMs)*time.Millisecond)
	}
	out := append(binary.BigEndian.AppendUint32(nil, uint32(status)), answer...)
	*size = C.int(len(out))
	return C.CBytes(out)
}

func fetch(c *http.Client, url, key string, body []byte, limit time.Duration) (int, []byte, error) {
	return fetchIn(context.Background(), c, url, key, body, limit)
}

func fetchIn(parent context.Context, c *http.Client, url, key string, body []byte, limit time.Duration) (int, []byte, error) {
	ctx, cancel := context.WithTimeout(parent, limit)
	defer cancel()
	method := http.MethodGet
	if len(body) > 0 {
		method = http.MethodPost
	}
	req, err := http.NewRequestWithContext(ctx, method, url, bytes.NewReader(body))
	if err != nil {
		return 0, nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	if key != "" {
		req.Header.Set("Authorization", "Bearer "+key)
	}
	resp, err := c.Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer resp.Body.Close()
	answer, err := io.ReadAll(io.LimitReader(resp.Body, maxAnswer))
	return resp.StatusCode, answer, err
}

func reason(err error) string {
	switch {
	case errors.Is(err, errOutside):
		return "outside"
	case errors.Is(err, context.DeadlineExceeded):
		return "timeout"
	default:
		return "unreachable"
	}
}
