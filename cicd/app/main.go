// demo-app: web service mẫu cho luồng CI/CD (Jenkins → Nexus → GitOps → Argo CD).
package main

import (
	"encoding/json"
	"log"
	"net/http"
	"os"
)

// version được gắn lúc build: -ldflags "-X main.version=<commit>"
var version = "dev"

type info struct {
	App      string `json:"app"`
	Version  string `json:"version"`
	Env      string `json:"env"`
	Hostname string `json:"hostname"`
	Message  string `json:"message"`
}

func newMux() *http.ServeMux {
	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", func(w http.ResponseWriter, _ *http.Request) {
		w.Write([]byte("ok"))
	})
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/" {
			http.NotFound(w, r)
			return
		}
		host, _ := os.Hostname()
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(info{
			App:      "demo-app",
			Version:  version,
			Env:      getenv("APP_ENV", "local"),
			Hostname: host,
			Message:  getenv("APP_MESSAGE", "Hello from demo-app"),
		})
	})
	return mux
}

func getenv(k, def string) string {
	if v := os.Getenv(k); v != "" {
		return v
	}
	return def
}

func main() {
	addr := ":" + getenv("PORT", "8080")
	log.Printf("demo-app %s listening on %s", version, addr)
	log.Fatal(http.ListenAndServe(addr, newMux()))
}
