// Module audio : FFmpeg sert à lire les sons que le moteur d'Edge ne décode pas
// (AC3, E-AC3, DTS, TrueHD…) et à choisir la piste audio.
// FFmpeg n'est téléchargé qu'avec l'accord de l'utilisateur, depuis les builds officiels.
package main

import (
	"archive/zip"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
)

const ffmpegZipURL = "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-lgpl.zip"

var ff struct {
	sync.Mutex
	downloading bool
	got, total  int64
	err         string
}

func exeName(n string) string {
	if runtime.GOOS == "windows" {
		return n + ".exe"
	}
	return n
}

func ffDir() string { return filepath.Join(appDir(), "ffmpeg") }

// Cherche ffmpeg/ffprobe : dossier de l'application, à côté de l'exe, puis le PATH.
func ffTool(name string) string {
	cands := []string{filepath.Join(ffDir(), exeName(name))}
	if exe, err := os.Executable(); err == nil {
		cands = append(cands, filepath.Join(filepath.Dir(exe), exeName(name)))
	}
	for _, c := range cands {
		if _, err := os.Stat(c); err == nil {
			return c
		}
	}
	if p, err := exec.LookPath(name); err == nil {
		return p
	}
	return ""
}

func ffInstalled() bool { return ffTool("ffmpeg") != "" && ffTool("ffprobe") != "" }

func ffInstall() {
	ff.Lock()
	if ff.downloading {
		ff.Unlock()
		return
	}
	ff.downloading, ff.got, ff.total, ff.err = true, 0, 0, ""
	ff.Unlock()

	err := func() error {
		if runtime.GOOS != "windows" {
			return errors.New("installe FFmpeg avec ton gestionnaire de paquets (Debian/Ubuntu : sudo apt install ffmpeg), puis relance TVoilà")
		}
		resp, err := client.Get(ffmpegZipURL)
		if err != nil {
			return errors.New(friendly(err))
		}
		defer resp.Body.Close()
		if resp.StatusCode >= 400 {
			return errors.New(friendlyStatus(resp.StatusCode))
		}
		ff.Lock()
		ff.total = resp.ContentLength
		ff.Unlock()
		os.MkdirAll(ffDir(), 0o755)
		tmp := filepath.Join(ffDir(), "telechargement.zip")
		f, err := os.Create(tmp)
		if err != nil {
			return err
		}
		buf := make([]byte, 256*1024)
		for {
			n, rerr := resp.Body.Read(buf)
			if n > 0 {
				if _, werr := f.Write(buf[:n]); werr != nil {
					f.Close()
					return werr
				}
				ff.Lock()
				ff.got += int64(n)
				ff.Unlock()
			}
			if rerr == io.EOF {
				break
			}
			if rerr != nil {
				f.Close()
				return errors.New("téléchargement interrompu")
			}
		}
		f.Close()
		defer os.Remove(tmp)

		zr, err := zip.OpenReader(tmp)
		if err != nil {
			return errors.New("archive FFmpeg invalide")
		}
		defer zr.Close()
		found := 0
		for _, zf := range zr.File {
			for _, n := range []string{"ffmpeg.exe", "ffprobe.exe"} {
				if strings.HasSuffix(zf.Name, "/bin/"+n) {
					rc, err := zf.Open()
					if err != nil {
						return err
					}
					out, err := os.Create(filepath.Join(ffDir(), n))
					if err != nil {
						rc.Close()
						return err
					}
					_, err = io.Copy(out, rc)
					rc.Close()
					out.Close()
					if err != nil {
						return err
					}
					found++
				}
			}
		}
		if found < 2 {
			return errors.New("ffmpeg.exe introuvable dans l'archive")
		}
		return nil
	}()

	ff.Lock()
	ff.downloading = false
	if err != nil {
		ff.err = err.Error()
	}
	ff.Unlock()
}

// ---------------------------------------------------------------- analyse des pistes

type AudioTrack struct {
	Index    int    `json:"index"` // numéro parmi les pistes audio (0, 1, 2…)
	Codec    string `json:"codec"`
	Lang     string `json:"lang"`
	Title    string `json:"title"`
	Channels int    `json:"channels"`
}

type ProbeResult struct {
	Duration float64      `json:"duration"`
	Video    string       `json:"video"`
	Audio    []AudioTrack `json:"audio"`
}

func ffProbe(ctx context.Context, src string) (*ProbeResult, error) {
	ctx, cancel := context.WithTimeout(ctx, 25*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, ffTool("ffprobe"), "-v", "error",
		"-user_agent", userAgent(), "-probesize", "5M", "-analyzeduration", "5M",
		"-show_entries", "stream=index,codec_type,codec_name,channels:stream_tags=language,title:format=duration",
		"-of", "json", src)
	hideWindow(cmd)
	out, err := cmd.Output()
	if err != nil {
		if ctx.Err() != nil {
			return nil, errors.New("analyse trop longue")
		}
		return nil, errors.New("analyse impossible")
	}
	var raw struct {
		Streams []struct {
			CodecType string            `json:"codec_type"`
			CodecName string            `json:"codec_name"`
			Channels  int               `json:"channels"`
			Tags      map[string]string `json:"tags"`
		} `json:"streams"`
		Format struct {
			Duration string `json:"duration"`
		} `json:"format"`
	}
	if err := json.Unmarshal(out, &raw); err != nil {
		return nil, err
	}
	res := &ProbeResult{Audio: []AudioTrack{}}
	res.Duration, _ = strconv.ParseFloat(raw.Format.Duration, 64)
	for _, s := range raw.Streams {
		switch s.CodecType {
		case "video":
			if res.Video == "" {
				res.Video = s.CodecName
			}
		case "audio":
			res.Audio = append(res.Audio, AudioTrack{Index: len(res.Audio), Codec: s.CodecName,
				Lang: s.Tags["language"], Title: s.Tags["title"], Channels: s.Channels})
		}
	}
	return res, nil
}

// ---------------------------------------------------------------- conversion à la volée

// Vidéo copiée telle quelle, son converti en AAC stéréo, sortie MPEG-TS lue par mpegts.js.
func handleTranscode(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	src := q.Get("u")
	if real, err := realURL(r.Context(), src); err == nil {
		src = real
	}
	if !strings.HasPrefix(src, "http://") && !strings.HasPrefix(src, "https://") {
		http.Error(w, "adresse invalide", 400)
		return
	}
	if !ffInstalled() {
		http.Error(w, "module audio non installé", 503)
		return
	}
	track, _ := strconv.Atoi(q.Get("a"))
	args := []string{"-hide_banner", "-loglevel", "error", "-user_agent", userAgent(),
		"-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "5"}
	if ss, err := strconv.ParseFloat(q.Get("ss"), 64); err == nil && ss > 0 {
		args = append(args, "-ss", fmt.Sprintf("%.2f", ss))
	}
	args = append(args, "-i", src,
		"-map", "0:v:0?", "-map", fmt.Sprintf("0:a:%d?", track),
		"-c:v", "copy", "-c:a", "aac", "-b:a", "192k", "-ac", "2",
		"-sn", "-dn", "-f", "mpegts", "-muxdelay", "0", "pipe:1")
	cmd := exec.CommandContext(r.Context(), ffTool("ffmpeg"), args...)
	hideWindow(cmd)
	out, err := cmd.StdoutPipe()
	if err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	if err := cmd.Start(); err != nil {
		http.Error(w, "FFmpeg ne démarre pas : "+err.Error(), 500)
		return
	}
	defer cmd.Wait()
	w.Header().Set("Content-Type", "video/mp2t")
	w.Header().Set("Cache-Control", "no-cache")
	flusher, _ := w.(http.Flusher)
	buf := make([]byte, 64*1024)
	for {
		n, err := out.Read(buf)
		if n > 0 {
			if _, werr := w.Write(buf[:n]); werr != nil {
				return // fenêtre fermée ou autre chaîne : FFmpeg est arrêté via le contexte
			}
			if flusher != nil {
				flusher.Flush()
			}
		}
		if err != nil {
			return
		}
	}
}

func ffAPI(mux *http.ServeMux) {
	mux.HandleFunc("/transcode", handleTranscode)
	mux.HandleFunc("/api/ffmpeg/status", func(w http.ResponseWriter, r *http.Request) {
		ff.Lock()
		defer ff.Unlock()
		writeJSON(w, map[string]any{"available": true, "installed": ffInstalled(),
			"downloading": ff.downloading, "got": ff.got, "total": ff.total, "error": ff.err})
	})
	mux.HandleFunc("/api/ffmpeg/install", func(w http.ResponseWriter, r *http.Request) {
		go ffInstall()
	})
	mux.HandleFunc("/api/probe", func(w http.ResponseWriter, r *http.Request) {
		var p struct{ URL string }
		if readJSON(r, &p) != nil || p.URL == "" {
			http.Error(w, "adresse manquante", 400)
			return
		}
		if !ffInstalled() {
			http.Error(w, "module audio non installé", 503)
			return
		}
		src, err := realURL(r.Context(), p.URL)
		if err != nil {
			http.Error(w, friendly(err), 502)
			return
		}
		res, err := ffProbe(r.Context(), src)
		if err != nil {
			http.Error(w, err.Error(), 502)
			return
		}
		writeJSON(w, res)
	})
}
