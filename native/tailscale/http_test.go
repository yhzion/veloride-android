package main

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestFetchSendsKeyAndNeverFollowsRedirects(t *testing.T) {
	var auth, method string
	elsewhere := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { t.Error("redirect was followed") }))
	defer elsewhere.Close()
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		auth, method = r.Header.Get("Authorization"), r.Method
		if r.URL.Path == "/moved" {
			http.Redirect(w, r, elsewhere.URL, http.StatusFound)
			return
		}
		w.WriteHeader(401)
		w.Write([]byte("no"))
	}))
	defer s.Close()
	c := &http.Client{CheckRedirect: newClient(nil).CheckRedirect}
	status, body, err := fetch(c, s.URL+"/v1/models", "k", nil, time.Second)
	if err != nil || status != 401 || string(body) != "no" || auth != "Bearer k" || method != "GET" {
		t.Fatal(status, string(body), err, auth, method)
	}
	if status, _, err = fetch(c, s.URL+"/moved", "k", []byte("{}"), time.Second); err != nil || status != 302 || method != "POST" {
		t.Fatal(status, err, method)
	}
}
