package main

import (
	"io"
	"net/http"
	"net/http/httptest"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

type answered struct {
	status int
	body   string
}

var cancelled = answered{0, "cancelled"}

func sending(handle int64, c *http.Client, url string) <-chan answered {
	done := make(chan answered, 1)
	go func() {
		status, body := roundTrip(handle, c, url, "", []byte("{}"), time.Minute)
		done <- answered{status, string(body)}
	}()
	return done
}

func soon[T any](t *testing.T, c <-chan T) (got T) {
	t.Helper()
	select {
	case got = <-c:
	case <-time.After(5 * time.Second):
		t.Fatal("still waiting")
	}
	return
}

func TestCancelEndsOnlyItsOwnRequest(t *testing.T) {
	entered, hungUp := make(chan string, 2), make(chan string, 2)
	open := make(chan struct{})
	answer := sync.OnceFunc(func() { close(open) })
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// Only with the body read does the server notice a caller that hangs up.
		io.Copy(io.Discard, r.Body)
		entered <- r.URL.Path
		select {
		case <-open:
			io.WriteString(w, r.URL.Path)
		case <-r.Context().Done():
			hungUp <- r.URL.Path
		}
	}))
	defer s.Close()
	defer answer()
	old, other := reserveCall(), reserveCall()
	defer releaseCall(old)
	defer releaseCall(other)
	stopped := sending(old, s.Client(), s.URL+"/old")
	kept := sending(other, s.Client(), s.URL+"/other")
	soon(t, entered)
	soon(t, entered)
	cancelCall(old)
	if got := soon(t, stopped); got != cancelled {
		t.Fatal(got)
	}
	if path := soon(t, hungUp); path != "/old" {
		t.Fatal(path)
	}
	select {
	case got := <-kept:
		t.Fatal("the other request ended", got)
	default:
	}
	answer()
	if got := soon(t, kept); got != (answered{200, "/other"}) {
		t.Fatal(got)
	}
}

func TestCancelledBeforeItBeginsSendsNothing(t *testing.T) {
	var arrived atomic.Int32
	s := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { arrived.Add(1) }))
	defer s.Close()
	handle := reserveCall()
	defer releaseCall(handle)
	cancelCall(handle)
	if got := soon(t, sending(handle, s.Client(), s.URL)); got != cancelled {
		t.Fatal(got)
	}
	releaseCall(handle)
	// Nor under a handle that was released.
	if got := soon(t, sending(handle, s.Client(), s.URL)); got != cancelled {
		t.Fatal(got)
	}
	if n := arrived.Load(); n != 0 {
		t.Fatal("sent", n)
	}
}

type transport func(*http.Request) (*http.Response, error)

func (f transport) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

// watched tells when a part of the answer has been read.
type watched struct {
	io.ReadCloser
	read chan struct{}
}

func (w watched) Read(p []byte) (int, error) {
	n, err := w.ReadCloser.Read(p)
	if n > 0 {
		select {
		case w.read <- struct{}{}:
		default:
		}
	}
	return n, err
}

func TestCancelWhileTheAnswerIsRead(t *testing.T) {
	hungUp, read := make(chan struct{}, 1), make(chan struct{}, 1)
	open := make(chan struct{})
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		io.Copy(io.Discard, r.Body)
		io.WriteString(w, "half")
		w.(http.Flusher).Flush()
		select {
		case <-r.Context().Done():
			hungUp <- struct{}{}
		case <-open:
		}
	}))
	defer s.Close()
	defer close(open)
	c := &http.Client{Transport: transport(func(r *http.Request) (*http.Response, error) {
		resp, err := s.Client().Transport.RoundTrip(r)
		if err == nil {
			resp.Body = watched{resp.Body, read}
		}
		return resp, err
	})}
	handle := reserveCall()
	defer releaseCall(handle)
	done := sending(handle, c, s.URL)
	soon(t, read)
	cancelCall(handle)
	if got := soon(t, done); got != cancelled {
		t.Fatal(got)
	}
	soon(t, hungUp)
}

func TestReleasedHandlesLeaveNothing(t *testing.T) {
	var wg sync.WaitGroup
	seen := map[int64]bool{}
	for range 100 {
		handle := reserveCall()
		if handle == 0 || seen[handle] {
			t.Fatal("handle used twice", handle)
		}
		seen[handle] = true
		wg.Go(func() { cancelCall(handle) })
		wg.Go(func() { releaseCall(handle) })
	}
	wg.Wait()
	for handle := range seen {
		cancelCall(handle)
		releaseCall(handle)
	}
	pendingMu.Lock()
	defer pendingMu.Unlock()
	if len(pending) != 0 {
		t.Fatal("left behind", len(pending))
	}
}
