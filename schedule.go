// Enregistrements programmés depuis le guide des programmes.
package main

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"sync"
	"time"
)

type Sched struct {
	ID     int64  `json:"id"`
	Name   string `json:"name"`
	URL    string `json:"url"`
	Start  int64  `json:"start"`  // début de l'émission (unix)
	Stop   int64  `json:"stop"`   // fin de l'émission (unix)
	Before int64  `json:"before"` // marge avant, en minutes
	After  int64  `json:"after"`  // marge après, en minutes
	State  string `json:"state"`  // planned, recording, done, missed, failed
	RecID  int64  `json:"recId"`
}

var (
	schMu   sync.Mutex
	scheds  []*Sched
	schPath string
)

func loadSchedules() {
	schPath = filepath.Join(appDir(), "programmation.json")
	if b, err := os.ReadFile(schPath); err == nil {
		json.Unmarshal(b, &scheds)
	}
	go scheduleLoop()
}

func saveSchedules() {
	// On ne garde que les 200 dernières entrées.
	if len(scheds) > 200 {
		scheds = scheds[len(scheds)-200:]
	}
	b, _ := json.Marshal(scheds)
	os.WriteFile(schPath, b, 0o600)
}

func scheduleLoop() {
	for {
		tickSchedules(time.Now().Unix())
		time.Sleep(10 * time.Second)
	}
}

func tickSchedules(now int64) {
	schMu.Lock()
	defer schMu.Unlock()
	changed := false
	for _, s := range scheds {
		begin, end := s.Start-s.Before*60, s.Stop+s.After*60
		switch s.State {
		case "planned":
			if now >= end {
				s.State = "missed" // l'application était fermée
				changed = true
			} else if now >= begin {
				rec := startRecording(s.Name, s.URL)
				s.RecID, s.State = rec.ID, "recording"
				changed = true
			}
		case "recording":
			recMu.Lock()
			var rec *Recording
			for _, r := range recs {
				if r.ID == s.RecID {
					rec = r
				}
			}
			recMu.Unlock()
			if rec == nil {
				s.State = "failed"
				changed = true
			} else if now >= end {
				rec.cancel()
				s.State = "done"
				changed = true
			} else if !rec.Running {
				if rec.Error != "" {
					s.State = "failed"
				} else {
					s.State = "done"
				}
				changed = true
			}
		}
	}
	if changed {
		saveSchedules()
	}
}

func hasPendingSchedules() bool {
	schMu.Lock()
	defer schMu.Unlock()
	for _, s := range scheds {
		if s.State == "planned" || s.State == "recording" {
			return true
		}
	}
	return false
}

func scheduleAPI(mux *http.ServeMux) {
	mux.HandleFunc("/api/schedule", func(w http.ResponseWriter, r *http.Request) {
		schMu.Lock()
		defer schMu.Unlock()
		out := scheds
		if out == nil {
			out = []*Sched{}
		}
		writeJSON(w, out)
	})
	mux.HandleFunc("/api/schedule/add", func(w http.ResponseWriter, r *http.Request) {
		var s Sched
		if readJSON(r, &s) != nil || s.URL == "" || s.Stop <= s.Start {
			http.Error(w, "programmation invalide", 400)
			return
		}
		schMu.Lock()
		s.ID = time.Now().UnixNano()
		s.State = "planned"
		scheds = append(scheds, &s)
		saveSchedules()
		schMu.Unlock()
		tickSchedules(time.Now().Unix())
		writeJSON(w, s)
	})
	mux.HandleFunc("/api/schedule/del", func(w http.ResponseWriter, r *http.Request) {
		var p struct{ ID int64 }
		readJSON(r, &p)
		schMu.Lock()
		kept := scheds[:0]
		for _, s := range scheds {
			if s.ID == p.ID {
				if s.State == "recording" {
					recMu.Lock()
					for _, rc := range recs {
						if rc.ID == s.RecID {
							rc.cancel()
						}
					}
					recMu.Unlock()
				}
				continue
			}
			kept = append(kept, s)
		}
		scheds = kept
		saveSchedules()
		schMu.Unlock()
	})
}
