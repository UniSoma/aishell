(ns aishell.docker.templates-test
  (:require [clojure.test :refer [deftest is testing]]
            [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [aishell.docker.templates :as templates]))

;; WORKAROUND(bbin-gensym-tmp): drop this whole test once upstream bbin no
;; longer writes the shim's temp deps.edn to (gensym "bbin"). See
;; aix-01m1ms2ngp23.
(deftest bbin-shim-temp-file-is-per-user
  (testing "the bbin install layer rewrites the gensym form to a per-user name"
    ;; The form sits inside a Clojure string literal in bbin, so its quotes
    ;; are backslash-escaped there and the sed has to match them escaped.
    (is (str/includes? templates/foundation-dockerfile
                       "sed -i 's|(gensym \\\\\"bbin\\\\\")|(gensym (str \\\\\"bbin-\\\\\" (System/getProperty \\\\\"user.name\\\\\") \\\\\"-\\\\\"))|g' /usr/local/bin/bbin")))
  (testing "the same layer fails the build unless exactly five forms were patched"
    (is (str/includes? templates/foundation-dockerfile
                       "test \"$(grep -o 'gensym (str \\\\\"bbin-\\\\\"' /usr/local/bin/bbin | wc -l)\" -eq 5"))
    (is (str/includes? templates/foundation-dockerfile "WORKAROUND(bbin-gensym-tmp)")))
  (testing "the entrypoint clears leftover shim temp files beside the sentinels"
    (is (str/includes? templates/entrypoint-script "rm -f /tmp/bbin*"))
    (is (str/includes? templates/entrypoint-script "WORKAROUND(bbin-gensym-tmp)"))))


(defn- env-without-sandbox-vars
  "The process env minus the variables an aishell Sandbox sets for the
   entrypoint. Inside a Sandbox the test process inherits them, so a block run
   with :extra-env would act on the real /aishell paths they name."
  []
  (apply dissoc (into {} (System/getenv)) ["AISHELL_CLAUDE_ADD_DIR" "AISHELL_PLAYBOOK_LINKS"]))

(defn- entrypoint-function
  "The entrypoint's shell function `name`, from its name to its closing brace."
  [name]
  (let [s templates/entrypoint-script
        start (str/index-of s (str "\n" name "() {\n"))
        end (str/index-of s "\n}\n" start)]
    (subs s (inc start) (+ end 3))))

(defn- run-functions!
  "Run `script` with bash -euc after the entrypoint functions `names`, with
   the process env minus the Sandbox's variables, plus `env`."
  [names script env]
  (p/shell {:out :string :err :string
            :env (merge (env-without-sandbox-vars) env)}
           "bash" "-euc" (str (str/join "\n" (map entrypoint-function names)) "\n" script)))

(defn- id [flag]
  (str/trim (:out (p/shell {:out :string} "id" flag))))

(defn- mountinfo!
  "Write a mountinfo file listing / and each of `mount-points` under dir. Returns its path."
  [dir mount-points]
  (let [path (str (fs/path dir "mountinfo"))]
    (spit path (apply str "22 1 0:1 / / rw - overlay overlay rw\n"
                      (map-indexed (fn [i mp] (str (+ 30 i) " 22 0:2 / " mp " rw - ext4 /dev/sda rw\n"))
                                   mount-points)))
    path))

(deftest in-mount-finds-a-mount-point-at-or-above-a-path
  (let [dir (str (fs/create-temp-dir))
        mi (mountinfo! dir ["/home/u/.local/share/opencode" "/home/u/my\\040dir" "/mnt/h"])
        in? (fn [path]
              (zero? (:exit (p/shell {:continue true :out :string :err :string}
                                     "bash" "-c" (str (entrypoint-function "mount_points") "\n"
                                                      (entrypoint-function "in_mount") "\n"
                                                      "in_mount \"$1\" \"$2\"")
                                     "in_mount" mi path))))]
    (try
      (is (in? "/home/u/.local/share/opencode"))
      (is (in? "/home/u/.local/share/opencode/x"))
      (is (in? "/home/u/my dir/f") "an escaped space in mountinfo")
      (is (in? "/mnt/h"))
      (is (not (in? "/mnt/hh")))
      (is (not (in? "/home/u")))
      (is (not (in? "/home/u/.local")))
      (is (not (in? "/")) "/ itself does not count")
      (finally (fs/delete-tree dir)))))

(defn- stub-bin!
  "A folder holding stubs for chown_tree: a stat that puts every path on
   filesystem 5, a find that lists the tree with each path at or under one of
   $OTHER_FS (one per line) on filesystem 9, and a chown that logs the paths
   it gets to $CHOWN_LOG. Returns the folder."
  [dir]
  (let [bin (fs/create-dirs (fs/path dir "bin"))]
    (spit (str (fs/path bin "stat")) "#!/bin/bash\necho 5\n")
    (spit (str (fs/path bin "find"))
          (str "#!/bin/bash\n"
               "/usr/bin/find \"$1\" -print0 | while IFS= read -r -d '' p; do\n"
               "  d=5\n"
               "  while IFS= read -r m; do\n"
               "    [ -n \"$m\" ] && case \"$p/\" in \"$m\"/*) d=9 ;; esac\n"
               "  done <<< \"$OTHER_FS\"\n"
               "  printf '%s %s\\0' \"$d\" \"$p\"\n"
               "done\n"))
    (spit (str (fs/path bin "chown"))
          "#!/bin/bash\nprintf '%s\\n' \"$3\" >> \"$CHOWN_LOG\"\n")
    (doseq [f ["stat" "find" "chown"]]
      (fs/set-posix-file-permissions (fs/path bin f) "rwxr-xr-x"))
    (str bin)))

(defn- chowned
  "The paths the entrypoint functions `names`, then `script`, hand to chown,
   sorted, with each path in `other-fs` and everything under it on another
   filesystem, as a mount is."
  [dir names script env other-fs]
  (let [log (str (fs/path dir "chown.log"))]
    (run-functions! names script
                    (merge {"PATH" (str (stub-bin! dir) ":" (System/getenv "PATH"))
                            "OTHER_FS" (str/join "\n" other-fs)
                            "CHOWN_LOG" log "USER_ID" "1" "GROUP_ID" "2"}
                           env))
    (sort (str/split-lines (slurp log)))))

(deftest chown-tree-leaves-out-mounts-inside-the-folder
  (let [dir (str (fs/create-temp-dir))
        tree (str (fs/path dir "local"))]
    (try
      (doseq [d ["share/opencode/x" "share/a[b]" "share/ab" "bin"]]
        (fs/create-dirs (fs/path tree d)))
      (spit (str (fs/path tree "share/a[b]/secret")) "")
      (spit (str (fs/path tree "share/ab/f")) "")
      (spit (str (fs/path tree "bin/shadow")) "")
      (testing "a mounted folder, a mounted single file and a mount whose name holds glob characters are left out, its look-alike sibling kept"
        (is (= (sort (map #(str tree %) ["" "/bin" "/share" "/share/ab" "/share/ab/f"]))
               (chowned dir ["chown_tree"] (str "chown_tree " tree) {}
                        [(str tree "/share/opencode") (str tree "/share/a[b]") (str tree "/bin/shadow")]))))
      (finally (fs/delete-tree dir)))))

(deftest entrypoint-links-the-claude-add-dir-to-agents-skills
  (let [home (str (fs/create-temp-dir))
        add-dir (str (fs/path home "claude-playbooks"))
        mi (mountinfo! home [])
        run-block! (fn [env mountinfo]
                     (run-functions! ["mount_points" "in_mount" "chown_tree" "link_claude_add_dir"]
                                     (str "link_claude_add_dir " mountinfo)
                                     (merge {"HOME" home "USER_ID" (id "-u") "GROUP_ID" (id "-g")} env)))]
    (try
      (fs/create-dirs (fs/path home ".agents" "skills"))
      (testing "with the env var set, the folder's .claude/skills links to ~/.agents/skills"
        (run-block! {"AISHELL_CLAUDE_ADD_DIR" add-dir} mi)
        (let [link (fs/path add-dir ".claude" "skills")]
          (is (fs/sym-link? link))
          (is (= (str (fs/path home ".agents" "skills")) (str (fs/read-link link))))))
      (testing "a second run leaves the same link"
        (run-block! {"AISHELL_CLAUDE_ADD_DIR" add-dir} mi)
        (is (= (str (fs/path home ".agents" "skills"))
               (str (fs/read-link (fs/path add-dir ".claude" "skills"))))))
      (testing "without the env var nothing is created"
        (fs/delete-tree add-dir)
        (run-block! {} mi)
        (is (not (fs/exists? add-dir))))
      (testing "a folder in a mount is left alone"
        (run-block! {"AISHELL_CLAUDE_ADD_DIR" add-dir} (mountinfo! home [home]))
        (is (not (fs/exists? add-dir))))
      (testing "a mount at the link is left alone"
        (run-block! {"AISHELL_CLAUDE_ADD_DIR" add-dir} (mountinfo! home [(str add-dir "/.claude")]))
        (is (not (fs/exists? add-dir))))
      (finally (fs/delete-tree home)))))

(deftest entrypoint-links-each-folder-playbook-skill-into-agents-skills
  (let [home (str (fs/create-temp-dir))
        skills (fs/path home ".agents" "skills")
        run-block! (fn [env]
                     (run-functions! ["link_playbook_skills"] "link_playbook_skills" (merge {"HOME" home} env)))]
    (try
      (fs/create-dirs skills)
      (testing "each <name>/<skill> becomes ~/.agents/skills/<skill>, pointing into the root bind"
        (run-block! {"AISHELL_PLAYBOOK_LINKS" "team/alpha mine/beta"})
        (is (= "/aishell/playbooks/team/skills/alpha" (str (fs/read-link (fs/path skills "alpha")))))
        (is (= "/aishell/playbooks/mine/skills/beta" (str (fs/read-link (fs/path skills "beta"))))))
      (testing "a pair outside the name rule is skipped, so no link lands outside ~/.agents/skills"
        (fs/create-dirs (fs/path home "victim"))
        (spit (str (fs/path home "victim" "file")) "keep")
        (run-block! {"AISHELL_PLAYBOOK_LINKS" "x/../../victim/file Team/alpha"})
        (is (= "keep" (slurp (str (fs/path home "victim" "file")))))
        (is (= 2 (count (fs/list-dir skills)))))
      (testing "an existing folder in place of a link stops the block instead of writing into it"
        (fs/create-dirs (fs/path skills "gamma"))
        (is (thrown? Exception (run-block! {"AISHELL_PLAYBOOK_LINKS" "team/gamma"})))
        (is (empty? (fs/list-dir (fs/path skills "gamma")))))
      (testing "a second run leaves the same links"
        (run-block! {"AISHELL_PLAYBOOK_LINKS" "team/alpha mine/beta"})
        (is (= "/aishell/playbooks/team/skills/alpha" (str (fs/read-link (fs/path skills "alpha"))))))
      (testing "without the env var nothing is linked"
        (fs/delete-tree skills)
        (fs/create-dirs skills)
        (run-block! {})
        (is (empty? (fs/list-dir skills))))
      (finally (fs/delete-tree home)))))

(deftest the-add-dir-chown-leaves-out-mount-points-inside-the-folder
  (let [dir (str (fs/create-temp-dir))
        add-dir (str (fs/path dir "claude-playbooks"))]
    (try
      (fs/create-dirs (fs/path add-dir ".claude" "x"))
      (spit (str (fs/path add-dir ".claude" "x" "f")) "")
      (is (= (sort [add-dir (str add-dir "/.claude") (str add-dir "/.claude/skills")])
             (chowned dir ["mount_points" "in_mount" "chown_tree" "link_claude_add_dir"]
                      (str "link_claude_add_dir " (mountinfo! dir []))
                      {"HOME" dir "AISHELL_CLAUDE_ADD_DIR" add-dir}
                      [(str add-dir "/.claude/x")])))
      (finally (fs/delete-tree dir)))))

(deftest root-commands-run-with-only-the-entrypoint-inputs-and-a-fixed-path
  (let [out (:out (run-functions! ["as_root_clean"]
                                  "ROOT_PATH=/usr/bin:/bin USER_HOME=/home/u USER_ID=7 GROUP_ID=8\nas_root_clean /usr/bin/env"
                                  {"LD_PRELOAD" "/x.so" "PATH" (str "/evil:" (System/getenv "PATH"))
                                   "GIT_CONFIG_GLOBAL" "/x" "AISHELL_CLAUDE_ADD_DIR" "/aishell/claude-playbooks"}))]
    (is (= #{"PATH=/usr/bin:/bin" "HOME=/home/u" "USER_ID=7" "GROUP_ID=8"
             "AISHELL_CLAUDE_ADD_DIR=/aishell/claude-playbooks"}
           (set (str/split-lines out))))))

(deftest every-root-step-goes-through-as-root-clean
  (let [s templates/entrypoint-script
        top-level (->> (str/split-lines s)
                       (remove #(re-find #"^\s*#" %))
                       (str/join "\n"))]
    (testing "gosu is called by path"
      (is (str/includes? s "GOSU=/usr/local/bin/gosu"))
      (is (str/includes? s "exec \"$GOSU\" \"$USER_ID:$GROUP_ID\" \"$@\""))
      (is (not (re-find #"(?m)^\s*(exec )?gosu " top-level))))
    (testing "root setup, the pre_start sentinel and the entrypoint sentinel run cleaned"
      (is (str/includes? s "as_root_clean /bin/bash -c \"set -e"))
      (is (str/includes? s "as_root_clean touch /tmp/pre-start.done"))
      (is (str/includes? s "as_root_clean /bin/sh -c 'touch /tmp/aishell.entrypoint-done")))
    (testing "the writes under ~ the Sandbox user can make run as the Sandbox user"
      (is (str/includes? s "as_user /bin/bash -c \"set -e")))
    (testing "the script parses"
      (is (zero? (:exit (p/shell {:in s :out :string :err :string :continue true} "bash" "-n")))))))
