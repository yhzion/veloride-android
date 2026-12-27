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

// tailnet_http sends one request: POST when there is a body, else GET. The answer is malloc'd,
// *size bytes long and freed by the caller: the HTTP status as four big-endian bytes, then the
// body. Status 0 means there was no answer, and the body says why.
//
//export tailnet_http
func tailnet_http(url, key *C.char, body unsafe.Pointer, bodySize, timeoutMs C.int, size *C.int) unsafe.Pointer {
	mu.Lock()
	c := client
	mu.Unlock()
	status, answer := 0, []byte("offline")
	if c != nil {
		var err error
		if status, answer, err = fetch(c, C.GoString(url), C.GoString(key), C.GoBytes(body, bodySize), time.Duration(timeoutMs)*time.Millisecond); err != nil {
			status, answer = 0, []byte(reason(err))
		}
	}
	out := append(binary.BigEndian.AppendUint32(nil, uint32(status)), answer...)
	*size = C.int(len(out))
	return C.CBytes(out)
}

func fetch(c *http.Client, url, key string, body []byte, limit time.Duration) (int, []byte, error) {
	ctx, cancel := context.WithTimeout(context.Background(), limit)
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
