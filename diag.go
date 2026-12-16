// Diagnostic d'un flux qui ne démarre pas : codes E01 à E07, affichés à l'utilisateur.
package main

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/url"
	"strings"
	"time"
)

type Diag struct {
	Code string `json:"code"` // "OK" si le serveur répond normalement
	Msg  string `json:"msg"`
	Hint string `json:"hint"`
}

var diagTexts = map[string][2]string{
	"E01": {"Pas de connexion Internet", "Vérifie le Wi-Fi ou la box, puis réessaie."},
	"E02": {"Serveur du fournisseur introuvable", "L'adresse du serveur est peut-être incorrecte, ou le fournisseur est hors service."},
	"E03": {"Serveur du fournisseur injoignable", "Le serveur ne répond pas ou refuse la connexion. Réessaie dans quelques minutes."},
	"E04": {"Accès refusé par le fournisseur", "Abonnement expiré, ou trop d'appareils connectés en même temps : ferme la lecture sur les autres appareils."},
	"E05": {"Flux introuvable", "Cette chaîne ou ce film n'existe plus chez le fournisseur. Actualise la playlist."},
	"E06": {"Panne chez le fournisseur", "Le serveur du fournisseur a un problème. Réessaie plus tard."},
	"E07": {"Le flux ne démarre pas", "Le serveur répond mais la vidéo ne vient pas : connexion trop lente, ou format non pris en charge."},
}

func diagResult(code string) Diag {
	t := diagTexts[code]
	return Diag{Code: code, Msg: t[0], Hint: t[1]}
}

// Internet est-il joignable ? (deux serveurs publics très fiables)
func internetUp() bool {
	for _, a := range []string{"1.1.1.1:443", "8.8.8.8:53"} {
		if c, err := net.DialTimeout("tcp", a, 3*time.Second); err == nil {
			c.Close()
			return true
		}
	}
	return false
}

func diagnose(raw string) Diag {
	if isStalker(raw) { // portail MAC : le lien de lecture doit d'abord être obtenu
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		real, err := realURL(ctx, raw)
		cancel()
		if err != nil {
			if !internetUp() {
				return diagResult("E01")
			}
			return diagResult("E04")
		}
		raw = real
	}
	u, err := url.Parse(raw)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		return diagResult("E05")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 7*time.Second)
	defer cancel()
	resp, err := get(ctx, raw, http.Header{"Range": []string{"bytes=0-2047"}})
	if err != nil {
		var dnsErr *net.DNSError
		if !internetUp() {
			return diagResult("E01")
		}
		if errors.As(err, &dnsErr) || strings.Contains(strings.ToLower(err.Error()), "no such host") {
			return diagResult("E02")
		}
		return diagResult("E03")
	}
	defer resp.Body.Close()
	switch c := resp.StatusCode; {
	case c == 401 || c == 403 || c == 405 || c == 458 || c == 512 || c == 513 || c == 884:
		return diagResult("E04")
	case c == 404 || c == 410:
		return diagResult("E05")
	case c >= 500:
		return diagResult("E06")
	case c >= 400:
		return diagResult("E04")
	}
	return Diag{Code: "OK", Msg: "Le serveur répond", Hint: "Chargement lent…"}
}

func diagAPI(mux *http.ServeMux) {
	mux.HandleFunc("/api/check", func(w http.ResponseWriter, r *http.Request) {
		var p struct{ URL string }
		if readJSON(r, &p) != nil || p.URL == "" {
			http.Error(w, "adresse manquante", 400)
			return
		}
		writeJSON(w, diagnose(p.URL))
	})
	// E07 sans sonde (le flux répond mais ne démarre pas) : textes communs.
	mux.HandleFunc("/api/check/texts", func(w http.ResponseWriter, r *http.Request) {
		out := map[string]Diag{}
		for k := range diagTexts {
			out[k] = diagResult(k)
		}
		writeJSON(w, out)
	})
}
