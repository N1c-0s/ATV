package main

// Portail MAC (« Stalker » / Ministra, le système des boîtiers MAG).
// TVoilà se présente au portail comme un boîtier MAG avec l'adresse MAC de l'abonnement.
// L'interface appelle /api/stalker pour les listes (le serveur ajoute les en-têtes et le
// jeton), et lit les vidéos par /stalker/play/… : le serveur demande au portail un lien
// de lecture (create_link) puis relaie le flux.

import (
	"context"
	"crypto/md5"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

const stkUA = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

type stkSession struct {
	api   string // adresse de load.php / portal.php qui a répondu
	token string
}

var (
	stkMu    sync.Mutex
	stkSess  = map[string]*stkSession{}
	stkLinks = map[string]stkLinkCache{}
)

type stkLinkCache struct {
	url string
	t   time.Time
}

func stkNormMAC(m string) string {
	m = strings.ToUpper(strings.TrimSpace(m))
	m = strings.NewReplacer("-", ":", ".", ":", " ", "").Replace(m)
	if len(m) == 12 && !strings.Contains(m, ":") {
		var b strings.Builder
		for i := 0; i < 12; i += 2 {
			if i > 0 {
				b.WriteByte(':')
			}
			b.WriteString(m[i : i+2])
		}
		m = b.String()
	}
	return m
}

func stkNormPortal(p string) string {
	p = strings.TrimSpace(p)
	if !strings.HasPrefix(p, "http://") && !strings.HasPrefix(p, "https://") {
		p = "http://" + p
	}
	return p
}

// Adresses possibles de l'API selon la façon dont le fournisseur donne son portail.
func stkCandidates(portal string) []string {
	u, err := url.Parse(portal)
	if err != nil {
		return nil
	}
	origin := u.Scheme + "://" + u.Host
	path := strings.TrimRight(u.Path, "/")
	path = strings.TrimSuffix(path, "/c")
	path = strings.TrimSuffix(path, "/index.html")
	out := []string{}
	add := func(s string) {
		for _, x := range out {
			if x == s {
				return
			}
		}
		out = append(out, s)
	}
	if strings.HasSuffix(u.Path, ".php") {
		add(origin + u.Path)
	}
	if path != "" {
		add(origin + path + "/server/load.php")
		add(origin + path + "/portal.php")
	}
	add(origin + "/portal.php")
	add(origin + "/stalker_portal/server/load.php")
	add(origin + "/server/load.php")
	add(origin + "/c/portal.php")
	return out
}

func stkHash(s string, n int) string {
	h := sha256.Sum256([]byte(s))
	x := strings.ToUpper(hex.EncodeToString(h[:]))
	if n > 0 && n < len(x) {
		return x[:n]
	}
	return x
}

func stkSerial(mac string) string {
	h := md5.Sum([]byte(mac))
	return strings.ToUpper(hex.EncodeToString(h[:]))[:13]
}

func stkRequest(ctx context.Context, api, portal, mac, token, q string) (int, []byte, error) {
	u := api + "?" + q
	if !strings.Contains(q, "JsHttpRequest") {
		u += "&JsHttpRequest=1-xml"
	}
	req, err := http.NewRequestWithContext(ctx, "GET", u, nil)
	if err != nil {
		return 0, nil, err
	}
	req.Header.Set("User-Agent", stkUA)
	req.Header.Set("X-User-Agent", "Model: MAG250; Link: WiFi")
	req.Header.Set("Referer", portal)
	req.Header.Set("Accept", "*/*")
	req.Header.Set("Cookie", "mac="+url.QueryEscape(mac)+"; stb_lang=fr; timezone="+url.QueryEscape("Europe/Paris"))
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := client.Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(io.LimitReader(resp.Body, 64<<20))
	return resp.StatusCode, b, err
}

func stkAuthFailed(code int, b []byte) bool {
	if code == 401 || code == 403 {
		return true
	}
	s := string(b[:min(len(b), 400)])
	return strings.Contains(s, "Authorization failed") || strings.Contains(s, "Access denied")
}

// Poignée de main + profil : renvoie une session (adresse d'API et jeton).
func stkConnect(ctx context.Context, portal, mac string) (*stkSession, error) {
	var lastErr error = errors.New("portail introuvable : vérifie l'adresse du portail")
	for _, api := range stkCandidates(portal) {
		code, b, err := stkRequest(ctx, api, portal, mac, "", "type=stb&action=handshake&token=&prehash=0")
		if err != nil {
			lastErr = err
			if ctx.Err() != nil {
				return nil, err
			}
			continue
		}
		var hs struct {
			Js struct {
				Token string `json:"token"`
			} `json:"js"`
		}
		if code != 200 || json.Unmarshal(b, &hs) != nil || hs.Js.Token == "" {
			continue
		}
		s := &stkSession{api: api, token: hs.Js.Token}
		sn := stkSerial(mac)
		dev := stkHash(mac, 0)
		prof := "type=stb&action=get_profile&hd=1&ver=" + url.QueryEscape("ImageDescription: 0.2.18-r23-250; ImageDate: Wed Aug 29 10:49:53 EEST 2018; PORTAL version: 5.6.2; API Version: JS API version: 343; STB API version: 146; Player Engine version: 0x58c") +
			"&num_banks=2&sn=" + sn + "&stb_type=MAG250&client_type=STB&image_version=218&video_out=hdmi&device_id=" + dev + "&device_id2=" + dev +
			"&signature=" + stkHash(sn+mac, 0) + "&auth_second_step=1&hw_version=1.7-BD-00&not_valid_token=0&metrics=" +
			url.QueryEscape(fmt.Sprintf(`{"mac":"%s","sn":"%s","type":"STB","model":"MAG250","uid":"%s","random":""}`, mac, sn, dev)) +
			"&hw_version_2=" + stkHash(mac, 40) + "&timestamp=" + strconv.FormatInt(time.Now().Unix(), 10) + "&api_signature=262&prehash="
		code, b, err = stkRequest(ctx, api, portal, mac, s.token, prof)
		if err != nil {
			return nil, err
		}
		if stkAuthFailed(code, b) {
			return nil, errors.New("le portail refuse cette adresse MAC (non autorisée ou abonnement expiré)")
		}
		return s, nil
	}
	return nil, lastErr
}

func stkGetSession(ctx context.Context, portal, mac string, fresh bool) (*stkSession, error) {
	key := portal + "|" + mac
	stkMu.Lock()
	s := stkSess[key]
	stkMu.Unlock()
	if s != nil && !fresh {
		return s, nil
	}
	s, err := stkConnect(ctx, portal, mac)
	if err != nil {
		return nil, err
	}
	stkMu.Lock()
	stkSess[key] = s
	stkMu.Unlock()
	return s, nil
}

// Appel au portail avec reconnexion automatique si le jeton a expiré.
func stkCall(ctx context.Context, portal, mac, q string) ([]byte, error) {
	portal, mac = stkNormPortal(portal), stkNormMAC(mac)
	for attempt := 0; attempt < 2; attempt++ {
		s, err := stkGetSession(ctx, portal, mac, attempt > 0)
		if err != nil {
			return nil, err
		}
		code, b, err := stkRequest(ctx, s.api, portal, mac, s.token, q)
		if err != nil {
			return nil, err
		}
		if stkAuthFailed(code, b) {
			continue
		}
		if code != 200 {
			return nil, fmt.Errorf("le portail a répondu %d", code)
		}
		return b, nil
	}
	return nil, errors.New("le portail refuse cette adresse MAC (non autorisée ou abonnement expiré)")
}

// Demande au portail un lien de lecture pour une chaîne (itv) ou une vidéo (vod).
func stkLink(ctx context.Context, portal, mac, typ, cmd, series string) (string, error) {
	key := portal + "|" + mac + "|" + typ + "|" + cmd + "|" + series
	stkMu.Lock()
	if c, ok := stkLinks[key]; ok && time.Since(c.t) < 45*time.Second {
		stkMu.Unlock()
		return c.url, nil
	}
	stkMu.Unlock()
	if typ != "vod" && typ != "itv" {
		typ = "itv"
	}
	q := "type=" + typ + "&action=create_link&cmd=" + url.QueryEscape(cmd) + "&series=" + url.QueryEscape(series) + "&forced_storage=0&disable_ad=0&download=0"
	b, err := stkCall(ctx, portal, mac, q)
	if err != nil {
		return "", err
	}
	var r struct {
		Js json.RawMessage `json:"js"`
	}
	json.Unmarshal(b, &r)
	var js struct {
		Cmd string `json:"cmd"`
	}
	json.Unmarshal(r.Js, &js)
	link := js.Cmd
	if link == "" {
		link = cmd // certains portails donnent déjà l'adresse directe
	}
	if i := strings.Index(link, "http"); i >= 0 {
		link = strings.TrimSpace(link[i:])
	} else {
		return "", errors.New("le portail n'a pas donné de lien de lecture")
	}
	stkMu.Lock()
	stkLinks[key] = stkLinkCache{link, time.Now()}
	stkMu.Unlock()
	return link, nil
}

// Messages du portail tels quels ; erreurs réseau traduites comme ailleurs.
func stkMsg(err error) string {
	m := err.Error()
	for _, p := range []string{"le portail", "portail introuvable", "cette adresse"} {
		if strings.HasPrefix(m, p) {
			return m
		}
	}
	return friendly(err)
}

func isStalker(u string) bool { return strings.Contains(u, "/stalker/play/") }

// Transforme une adresse /stalker/play/… (relative ou http://127.0.0.1:port/…) en adresse réelle.
func realURL(ctx context.Context, u string) (string, error) {
	if !isStalker(u) {
		return u, nil
	}
	p, err := url.Parse(u)
	if err != nil {
		return "", err
	}
	q := p.Query()
	return stkLink(ctx, q.Get("p"), q.Get("m"), q.Get("t"), q.Get("c"), q.Get("s"))
}

func stalkerAPI(mux *http.ServeMux) {
	mux.HandleFunc("/api/stalker", func(w http.ResponseWriter, r *http.Request) {
		var p struct{ Portal, Mac, Q string }
		if readJSON(r, &p) != nil || p.Portal == "" || p.Mac == "" || p.Q == "" {
			http.Error(w, "portail ou adresse MAC manquant", 400)
			return
		}
		b, err := stkCall(r.Context(), p.Portal, p.Mac, p.Q)
		if err != nil {
			http.Error(w, stkMsg(err), 502)
			return
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.Write(b)
	})
	// Lecture : lien demandé au portail puis flux relayé (avec les sauts dans la vidéo).
	mux.HandleFunc("/stalker/play/", func(w http.ResponseWriter, r *http.Request) {
		real, err := realURL(r.Context(), r.URL.String())
		if err != nil {
			http.Error(w, stkMsg(err), 502)
			return
		}
		r2 := r.Clone(r.Context())
		r2.URL, _ = url.Parse("/proxy?u=" + url.QueryEscape(real))
		proxyWith(w, r2, "/proxy?u=")
	})
	// Programme d'une chaîne, au même format que Xtream (pour le lecteur Android et l'interface).
	mux.HandleFunc("/stalker/epg", func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		b, err := stkCall(r.Context(), q.Get("p"), q.Get("m"), "type=itv&action=get_short_epg&ch_id="+url.QueryEscape(q.Get("ch"))+"&size=10")
		if err != nil {
			http.Error(w, stkMsg(err), 502)
			return
		}
		writeJSON(w, map[string]any{"epg_listings": stkEpgToXtream(b)})
	})
}

func stkEpgToXtream(b []byte) []map[string]string {
	var r struct {
		Js json.RawMessage `json:"js"`
	}
	json.Unmarshal(b, &r)
	var list []map[string]any
	if json.Unmarshal(r.Js, &list) != nil {
		var obj struct {
			Data []map[string]any `json:"data"`
		}
		json.Unmarshal(r.Js, &obj)
		list = obj.Data
	}
	out := []map[string]string{}
	enc := func(v any) string { s, _ := v.(string); return base64.StdEncoding.EncodeToString([]byte(s)) }
	num := func(v any) string {
		switch x := v.(type) {
		case float64:
			return strconv.FormatInt(int64(x), 10)
		case string:
			return x
		}
		return ""
	}
	for _, e := range list {
		out = append(out, map[string]string{"title": enc(e["name"]), "description": enc(e["descr"]),
			"start_timestamp": num(e["start_timestamp"]), "stop_timestamp": num(e["stop_timestamp"])})
	}
	return out
}
