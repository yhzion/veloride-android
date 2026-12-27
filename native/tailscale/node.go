// The app's own Tailscale node: tsnet in a shared library, one node per process.
//
// The JNI functions in jni.c call the exports below; TailnetNative.kt declares them.
// Every string returned is malloc'd and freed by the caller. Nothing here logs: tsnet's
// user log contains the login address, which lets whoever opens it add this phone to a tailnet.
package main

//#include <stdlib.h>
import "C"

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"os"
	"path/filepath"
	"sync"
	"time"

	"tailscale.com/tsnet"
)

var (
	mu     sync.Mutex
	node   *tsnet.Server
	client *http.Client // for the running node
)

func main() {}

func quiet(string, ...any) {}

func text(err error) *C.char {
	if err == nil {
		return nil
	}
	return C.CString(err.Error())
}

// tailnet_start starts the node with its state in dir. It returns NULL once tsnet runs;
// login and the way to the tailnet follow in the background, see tailnet_status.
//
//export tailnet_start
func tailnet_start(dir, hostname *C.char) *C.char {
	mu.Lock()
	defer mu.Unlock()
	if node != nil {
		return nil
	}
	return text(start(C.GoString(dir), C.GoString(hostname)))
}

func start(dir, hostname string) error {
	for k, v := range map[string]string{
		// Without a directory of its own the log state looks for a system one and panics.
		"TS_LOGS_DIR": dir,
		// Nothing about the phone's traffic goes to Tailscale's log server.
		"TS_NO_LOGS_NO_SUPPORT": "true",
		// Running then means the control server answered, not that an old map was on disk.
		"TS_USE_CACHED_NETMAP": "false",
	} {
		if err := os.Setenv(k, v); err != nil {
			return err
		}
	}
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	s := &tsnet.Server{Dir: dir, Hostname: hostname, Logf: quiet, UserLogf: quiet}
	if err := s.Start(); err != nil {
		s.Close()
		return err
	}
	node, client = s, newClient(s)
	return nil
}

// tailnet_stop closes the node. The login stays in its directory.
//
//export tailnet_stop
func tailnet_stop() {
	mu.Lock()
	defer mu.Unlock()
	stop()
}

func stop() {
	if node != nil {
		client.CloseIdleConnections()
		node.Close()
		node, client = nil, nil
	}
}

// tailnet_status is what the app shows of ipnstate.Status, NULL while no node runs or none can be read.
//
//export tailnet_status
func tailnet_status() *C.char {
	mu.Lock()
	defer mu.Unlock()
	if node == nil {
		return nil
	}
	lc, err := node.LocalClient()
	if err != nil {
		return nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	st, err := lc.StatusWithoutPeers(ctx)
	if err != nil {
		return nil
	}
	out := struct {
		State   string   `json:"state"`
		AuthURL string   `json:"authUrl"`
		Name    string   `json:"name"`
		Tailnet string   `json:"tailnet"`
		IPs     []string `json:"ips"`
		Health  []string `json:"health"`
	}{State: st.BackendState, AuthURL: st.AuthURL, IPs: []string{}, Health: append([]string{}, st.Health...)}
	if st.Self != nil {
		out.Name = st.Self.DNSName
	}
	if st.CurrentTailnet != nil {
		out.Tailnet = st.CurrentTailnet.Name
	}
	for _, ip := range st.TailscaleIPs {
		out.IPs = append(out.IPs, ip.String())
	}
	raw, err := json.Marshal(out)
	if err != nil {
		return nil
	}
	return C.CString(string(raw))
}

// tailnet_logout removes this phone from the tailnet and closes the node. NULL when the control
// server has confirmed it; otherwise the login is as it was, and the node has to be started again.
//
//export tailnet_logout
func tailnet_logout() *C.char {
	mu.Lock()
	defer mu.Unlock()
	if node == nil {
		return text(errors.New("no node"))
	}
	file := filepath.Join(node.Dir, "tailscaled.state")
	// Logout marks the state on disk as logged out before it has asked the server.
	before, err := os.ReadFile(file)
	if err != nil {
		return text(err)
	}
	lc, err := node.LocalClient()
	if err != nil {
		return text(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	err = lc.Logout(ctx)
	stop()
	if err != nil {
		return text(errors.Join(err, replace(file, before)))
	}
	return nil
}

func replace(file string, data []byte) error {
	tmp := file + ".tmp"
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, file)
}
