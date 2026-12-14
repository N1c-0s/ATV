// Diffuser vers une TV : la TV ouvre une page web servie par TVoilà sur le réseau
// local (navigateur de la TV, rien à installer). Accès protégé par un code à 6 chiffres.
package main

import (
	"crypto/rand"
	"fmt"
	"io/fs"
	"math/big"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

var cast struct {
	sync.Mutex
	on       bool
	code     string
	port     int
	srv      *http.Server
	seq      int64          // numéro de la dernière vidéo envoyée
	play     map[string]any // dernière vidéo envoyée
	ctlSeq   int64          // numéro de la dernière commande (pause, avance…)
	ctl      map[string]any
	report   map[string]any // état renvoyé par la TV (position, durée, titre…)
	lastSeen time.Time
	fails    map[string][]time.Time // essais de code ratés, par adresse
}

func randomCode() string {
	n, _ := rand.Int(rand.Reader, big.NewInt(1000000))
	return fmt.Sprintf("%06d", n.Int64())
}

// Adresses IPv4 du réseau local (Wi-Fi / Ethernet).
func lanAddresses() []string {
	var out, other []string
	ifs, _ := net.Interfaces()
	for _, i := range ifs {
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := i.Addrs()
		for _, a := range addrs {
			ipn, ok := a.(*net.IPNet)
			if !ok || ipn.IP.To4() == nil {
				continue
			}
			if ipn.IP.IsPrivate() {
				out = append(out, ipn.IP.String())
			} else {
				other = append(other, ipn.IP.String())
			}
		}
	}
	if len(out) == 0 {
		return other // réseau inhabituel : on propose quand même les autres adresses
	}
	return out
}

// Vérifie le code ; bloque une adresse après 8 erreurs en une minute.
func castAuth(w http.ResponseWriter, r *http.Request) bool {
	ip, _, _ := net.SplitHostPort(r.RemoteAddr)
	cast.Lock()
	defer cast.Unlock()
	now := time.Now()
	recent := cast.fails[ip][:0]
	for _, t := range cast.fails[ip] {
		if now.Sub(t) < time.Minute {
			recent = append(recent, t)
		}
	}
	cast.fails[ip] = recent
	if len(recent) >= 8 {
		http.Error(w, "trop d'essais, attends une minute", 429)
		return false
	}
	if !cast.on || r.URL.Query().Get("k") != cast.code {
		cast.fails[ip] = append(cast.fails[ip], now)
		http.Error(w, "code incorrect", 403)
		return false
	}
	return true
}

func castMux() http.Handler {
	mux := http.NewServeMux()
	sub, _ := fs.Sub(webFiles, "web")
	files := http.FileServer(http.FS(sub))
	// Seuls la page TV et ses fichiers sont accessibles depuis le réseau.
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		p := r.URL.Path
		switch {
		case p == "/" || p == "/tv":
			b, _ := fs.ReadFile(sub, "tv.html")
			w.Header().Set("Content-Type", "text/html; charset=utf-8")
			w.Write(b)
		case p == "/hls.min.js" || p == "/mpegts.js" || p == "/logo-mark.svg" || strings.HasPrefix(p, "/fonts/"):
			files.ServeHTTP(w, r)
		default:
			http.NotFound(w, r)
		}
	})
	mux.HandleFunc("/tv/state", func(w http.ResponseWriter, r *http.Request) {
		if !castAuth(w, r) {
			return
		}
		cast.Lock()
		cast.lastSeen = time.Now()
		st := map[string]any{"seq": cast.seq, "play": cast.play, "ctlSeq": cast.ctlSeq, "ctl": cast.ctl}
		cast.Unlock()
		writeJSON(w, st)
	})
	mux.HandleFunc("/tv/report", func(w http.ResponseWriter, r *http.Request) {
		if !castAuth(w, r) {
			return
		}
		var rep map[string]any
		readJSON(r, &rep)
		cast.Lock()
		cast.report, cast.lastSeen = rep, time.Now()
		cast.Unlock()
	})
	mux.HandleFunc("/tv/proxy", func(w http.ResponseWriter, r *http.Request) {
		if castAuth(w, r) {
			proxyWith(w, r, "/tv/proxy?k="+r.URL.Query().Get("k")+"&u=")
		}
	})
	mux.HandleFunc("/tv/check", func(w http.ResponseWriter, r *http.Request) {
		if castAuth(w, r) {
			writeJSON(w, diagnose(r.URL.Query().Get("u")))
		}
	})
	mux.HandleFunc("/tv/check/texts", func(w http.ResponseWriter, r *http.Request) {
		if castAuth(w, r) {
			writeJSON(w, map[string]Diag{"E07": diagResult("E07")})
		}
	})
	mux.HandleFunc("/tv/transcode", func(w http.ResponseWriter, r *http.Request) {
		if castAuth(w, r) {
			handleTranscode(w, r)
		}
	})
	return mux
}

func castStart() error {
	cast.Lock()
	defer cast.Unlock()
	if cast.on {
		return nil
	}
	var ln net.Listener
	var err error
	for p := 8765; p < 8780; p++ { // port fixe si possible, pour garder l'adresse en favori sur la TV
		if ln, err = net.Listen("tcp", fmt.Sprintf("0.0.0.0:%d", p)); err == nil {
			break
		}
	}
	if err != nil {
		return err
	}
	cast.port = ln.Addr().(*net.TCPAddr).Port
	if c, _ := cfg["castCode"].(string); len(c) == 6 {
		cast.code = c // même code d'une fois à l'autre : la TV s'en souvient
	} else {
		cast.code = randomCode()
		cfgMu.Lock()
		cfg["castCode"] = cast.code
		saveConfig()
		cfgMu.Unlock()
	}
	cast.fails = map[string][]time.Time{}
	cast.srv = &http.Server{Handler: castMux()}
	cast.on = true
	go cast.srv.Serve(ln)
	return nil
}

func castStop() {
	cast.Lock()
	defer cast.Unlock()
	if cast.on {
		cast.srv.Close()
		cast.on, cast.play, cast.report = false, nil, nil
	}
}

func castAPI(mux *http.ServeMux) {
	status := func(w http.ResponseWriter) {
		cast.Lock()
		defer cast.Unlock()
		var addrs []string
		if cast.on {
			for _, ip := range lanAddresses() {
				addrs = append(addrs, fmt.Sprintf("%s:%d", ip, cast.port))
			}
		}
		writeJSON(w, map[string]any{"on": cast.on, "code": cast.code, "addresses": addrs,
			"connected": cast.on && time.Since(cast.lastSeen) < 6*time.Second, "report": cast.report, "seq": cast.seq})
	}
	mux.HandleFunc("/api/cast/status", func(w http.ResponseWriter, r *http.Request) { status(w) })
	mux.HandleFunc("/api/cast/start", func(w http.ResponseWriter, r *http.Request) {
		if err := castStart(); err != nil {
			http.Error(w, "impossible d'ouvrir le partage réseau : "+err.Error(), 500)
			return
		}
		status(w)
	})
	mux.HandleFunc("/api/cast/stop", func(w http.ResponseWriter, r *http.Request) { castStop(); status(w) })
	mux.HandleFunc("/api/cast/newcode", func(w http.ResponseWriter, r *http.Request) {
		cast.Lock()
		cast.code = randomCode()
		cfgMu.Lock()
		cfg["castCode"] = cast.code
		saveConfig()
		cfgMu.Unlock()
		cast.Unlock()
		status(w)
	})
	// Envoie une vidéo à la TV : {url, title, live, kind, startAt, audio, transcode}
	mux.HandleFunc("/api/cast/play", func(w http.ResponseWriter, r *http.Request) {
		var p map[string]any
		if readJSON(r, &p) != nil {
			http.Error(w, "données invalides", 400)
			return
		}
		cast.Lock()
		cast.seq++
		p["seq"] = cast.seq
		cast.play, cast.report = p, nil
		cast.Unlock()
		status(w)
	})
	// Commande de télécommande : {action: pause|resume|seek|stop|volume, value}
	mux.HandleFunc("/api/cast/cmd", func(w http.ResponseWriter, r *http.Request) {
		var p map[string]any
		if readJSON(r, &p) != nil {
			http.Error(w, "données invalides", 400)
			return
		}
		cast.Lock()
		cast.ctlSeq++
		p["seq"] = cast.ctlSeq
		cast.ctl = p
		if p["action"] == "stop" {
			cast.play = nil
		}
		cast.Unlock()
		status(w)
	})
}
