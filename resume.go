// Reprise de lecture : position de chaque film / épisode, et épisodes déjà vus.
package main

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"
)

type ResumeEntry struct {
	Pos  float64 `json:"pos"`  // secondes
	Dur  float64 `json:"dur"`  // secondes (0 si inconnue)
	T    int64   `json:"t"`    // date de la dernière lecture (unix)
	Name string  `json:"name"` // titre affiché
	Done bool    `json:"done"` // vu jusqu'au bout
}

var (
	resMu   sync.Mutex
	resume  = map[string]*ResumeEntry{}
	resPath string
)

func loadResume() {
	resPath = filepath.Join(appDir(), "reprise.json")
	if b, err := os.ReadFile(resPath); err == nil {
		json.Unmarshal(b, &resume)
	}
}

func saveResume() {
	// On garde les 1000 lectures les plus récentes.
	if len(resume) > 1000 {
		type kv struct {
			k string
			t int64
		}
		all := make([]kv, 0, len(resume))
		for k, v := range resume {
			all = append(all, kv{k, v.T})
		}
		sort.Slice(all, func(i, j int) bool { return all[i].t > all[j].t })
		for _, x := range all[1000:] {
			delete(resume, x.k)
		}
	}
	b, _ := json.Marshal(resume)
	os.WriteFile(resPath, b, 0o600)
}

func resumeAPI(mux *http.ServeMux) {
	mux.HandleFunc("/api/resume", func(w http.ResponseWriter, r *http.Request) {
		resMu.Lock()
		defer resMu.Unlock()
		if r.Method == "POST" {
			var p struct {
				URL  string
				Pos  float64
				Dur  float64
				Name string
			}
			if readJSON(r, &p) != nil || p.URL == "" {
				http.Error(w, "données invalides", 400)
				return
			}
			if p.Pos < 0 {
				delete(resume, p.URL)
			} else {
				resume[p.URL] = &ResumeEntry{Pos: p.Pos, Dur: p.Dur, T: time.Now().Unix(), Name: p.Name,
					Done: p.Dur > 0 && p.Pos >= p.Dur*0.93}
			}
			saveResume()
		}
		writeJSON(w, resume)
	})
}
