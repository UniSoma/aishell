(ns aishell.validation-test
  (:require [clojure.test :refer [deftest is testing]]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [aishell.output :as output]
            [aishell.util :as util]
            [aishell.validation :as validation]))

(defn- reject
  "Run check-claude-shared-paths, treating output/error as a hard reject.
   Returns the captured stderr message when the run rejects, or nil when it
   passes without calling output/error."
  [paths]
  (let [err (java.io.StringWriter.)]
    (binding [*err* err]
      (with-redefs [output/exit! (fn [_] (throw (ex-info "rejected" {})))]
        (try
          (validation/check-claude-shared-paths paths)
          nil
          (catch clojure.lang.ExceptionInfo _
            (str err)))))))

(deftest check-claude-shared-paths-allows-safe-entries
  (testing "safe relative entries do not reject"
    (is (nil? (reject ["output-styles" "my-scripts" "notes/todo.md" "bin/run.sh"])))
    (is (nil? (reject nil)))
    (is (nil? (reject [])))))

(deftest check-claude-shared-paths-rejects-machine-state
  (testing "machine-state collisions reject with the offending entry named"
    (doseq [entry ["daemon.lock" "daemon" "daemon/roster.json" "roster.json"
                   "jobs" "tasks" "sessions" "session-env"
                   "shell-snapshots" "file-history" "__store.db"]]
      (let [msg (reject [entry])]
        (is (some? msg) (str entry " should be rejected"))
        (is (re-find (re-pattern (java.util.regex.Pattern/quote entry)) msg)
            (str "message should name " entry))
        (is (re-find #"(?i)machine state" msg))))))

(deftest check-claude-shared-paths-rejects-absolute
  (testing "absolute paths reject"
    (is (some? (reject ["/etc/passwd"])))
    (is (some? (reject ["~/secrets"])))
    (is (re-find #"(?i)absolute" (reject ["/etc/passwd"])))))

(deftest check-claude-shared-paths-rejects-escapes
  (testing "'..' escapes above ~/.claude reject"
    (is (some? (reject ["../outside"])))
    (is (some? (reject ["a/../../outside"])))
    (is (re-find #"escapes" (reject ["../outside"]))))
  (testing "'..' that stays within ~/.claude is allowed"
    (is (nil? (reject ["a/../b"])))))

(defn- refuse
  "Run check-project-dir! with HOME redirected to `home`. Returns the
   captured stderr message when it refuses, or nil when it lets the
   directory through."
  [project-dir home]
  (let [err (java.io.StringWriter.)]
    (binding [*err* err]
      (with-redefs [util/get-home (constantly home)
                    output/exit! (fn [_] (throw (ex-info "refused" {})))]
        (try
          (validation/check-project-dir! project-dir)
          nil
          (catch clojure.lang.ExceptionInfo _
            (str err)))))))

(deftest home-dir-conflict-refuses-home-and-its-ancestors
  (let [tmp (str (fs/create-temp-dir))
        home (str (fs/create-dirs (fs/path tmp "users" "me")))
        project (str (fs/create-dirs (fs/path home "src" "proj")))]
    (try
      (testing "the home directory itself"
        (is (re-find #"is your home directory" (validation/home-dir-conflict home home))))
      (testing "a trailing slash does not change the answer"
        (is (some? (validation/home-dir-conflict (str home "/") home))))
      (testing "every ancestor of home, up to the filesystem root"
        (doseq [dir [(str (fs/path tmp "users")) tmp "/"]]
          (let [reason (validation/home-dir-conflict dir home)]
            (is (some? reason) (str dir " should be refused"))
            (is (re-find #"contains your home directory" reason)))))
      (testing "a symlink to home resolves to home"
        (let [link (str (fs/path tmp "home-link"))]
          (fs/create-sym-link link home)
          (is (re-find #"is your home directory" (validation/home-dir-conflict link home)))
          (is (some? (validation/home-dir-conflict home link)))))
      (testing "a sibling whose name merely prefixes home's is not an ancestor"
        (let [sibling (str (fs/create-dirs (fs/path tmp "users" "me2")))]
          (is (nil? (validation/home-dir-conflict sibling home)))))
      (testing "a project inside home passes"
        (is (nil? (validation/home-dir-conflict project home))))
      (finally
        (fs/delete-tree tmp)))))

(deftest check-project-dir-exits-with-a-named-reason
  (let [tmp (str (fs/create-temp-dir))
        home (str (fs/create-dirs (fs/path tmp "me")))]
    (try
      (testing "from home: names the directory, the reason, and the --unsafe limit"
        (let [msg (refuse home home)]
          (is (some? msg))
          (is (str/includes? msg home))
          (is (str/includes? msg "home directory"))
          (is (str/includes? msg "--unsafe does not override"))))
      (testing "from an ancestor of home"
        (is (str/includes? (refuse tmp home) "contains your home directory")))
      (testing "a normal project directory passes silently"
        (is (nil? (refuse (str (fs/create-dirs (fs/path home "proj"))) home))))
      (finally
        (fs/delete-tree tmp)))))


;; docker_args and mounts refused for weakening the Sandbox's isolation

(defn- refuse-docker-args
  "Run check-refused-entries! on the entries refused-entries finds in
   docker-args tokens and mount sources, treating output/error as a hard
   reject. Returns {:error <stderr>} on a refusal, else {:warnings <stderr>}."
  [{:keys [docker-args mounts unsafe?]}]
  (let [err (java.io.StringWriter.)]
    (binding [*err* err]
      (with-redefs [output/exit! (fn [_] (throw (ex-info "rejected" {})))]
        (try
          (validation/check-refused-entries!
           (validation/refused-entries {:docker-args docker-args :mount-sources mounts})
           unsafe?)
          {:warnings (str err)}
          (catch clojure.lang.ExceptionInfo _
            {:error (str err)}))))))

(deftest refused-docker-args-exit-naming-each-entry
  (doseq [flag ["--privileged" "--cap-add" "--cap-drop" "--security-opt" "--network"
                "--net" "--runtime" "--pid" "--userns" "--ipc" "--uts" "--cgroupns"
                "--device" "--device-cgroup-rule" "--volumes-from"
                "--entrypoint" "--env-file" "--health-cmd"]]
    (testing (str flag " written with =")
      (let [{:keys [error]} (refuse-docker-args {:docker-args [(str flag "=x")]})]
        (is (some? error) flag)
        (is (str/includes? (str error) (str flag "=x")) flag)))
    (testing (str flag " written as two tokens")
      (let [{:keys [error]} (refuse-docker-args {:docker-args ["--hostname=box" flag "x"]})]
        (is (some? error) flag)
        (is (str/includes? (str error) flag) flag))))
  (testing "a token naming docker.sock is refused"
    (let [{:keys [error]} (refuse-docker-args
                           {:docker-args ["-v" "/var/run/docker.sock:/var/run/docker.sock"]})]
      (is (str/includes? (str error) "/var/run/docker.sock:/var/run/docker.sock"))))
  (testing "every refused entry is named, not only the first"
    (let [{:keys [error]} (refuse-docker-args
                           {:docker-args ["--privileged" "--network" "host" "--pid=host"]})]
      (is (str/includes? error "--privileged"))
      (is (str/includes? error "--network host"))
      (is (str/includes? error "--pid=host"))))
  (testing "the message names the override and says --unsafe does not apply"
    (let [{:keys [error]} (refuse-docker-args {:docker-args ["--privileged"]})]
      (is (str/includes? error "--unsafe-docker-args"))
      (is (str/includes? error "--unsafe does not override")))))

(deftest docker-sock-mount-source-is-refused
  (let [{:keys [error]} (refuse-docker-args {:mounts ["/var/run/docker.sock"]})]
    (is (str/includes? (str error) "mounts: /var/run/docker.sock"))))

(deftest allowed-docker-args-pass-silently
  (let [{:keys [error warnings]} (refuse-docker-args
                                  {:docker-args ["--hostname=box" "--add-host" "db:10.0.0.1"
                                                 "--pids-limit=100" "--gpus" "all" "-u" "1000"
                                                 "--memory-swap=4g" "-e" "FOO=bar"]
                                   :mounts ["/home/me/.ssh" "/data"]})]
    (is (nil? error))
    (is (= "" warnings))))

(deftest unsafe-docker-args-lets-entries-through-and-names-each
  (let [{:keys [error warnings]} (refuse-docker-args
                                  {:docker-args ["--privileged" "--network=host"]
                                   :mounts ["/var/run/docker.sock"]
                                   :unsafe? true})]
    (is (nil? error))
    (is (str/includes? warnings "--privileged"))
    (is (str/includes? warnings "--network=host"))
    (is (str/includes? warnings "/var/run/docker.sock"))
    (is (= 3 (count (re-seq #"--unsafe-docker-args let through" warnings))))))


;; docker_args, mounts and env entries that reach what the entrypoint does as root

(defn- refused
  "The entries refused-entries reports for `inputs`, as [key entry] pairs."
  [inputs]
  (mapv (juxt :key :entry) (validation/refused-entries inputs)))

(deftest tokens-docker-reads-as-the-image-or-its-command-are-refused
  (testing "a token after the flags"
    (is (= [["docker_args" "ubuntu"] ["docker_args" "bash"]]
           (refused {:docker-args ["--cpus" "2" "ubuntu" "bash"]}))))
  (testing "-- and every token after it"
    (is (= [["docker_args" "--"] ["docker_args" "id"]]
           (refused {:docker-args ["--" "id"]}))))
  (testing "a token after a no-value flag, long or grouped short"
    (is (= [["docker_args" "img"]] (refused {:docker-args ["--init" "img"]})))
    (is (= [["docker_args" "img"]] (refused {:docker-args ["-it" "img"]})))))

(deftest flag-values-are-not-positional
  (is (= [] (refused {:docker-args ["--init" "--rm" "-it" "--cpus" "2" "-e" "BAR=1"
                                    "--hostname=box" "--tmpfs" "/tmp" "-v" "/data:/data"
                                    "-w" "/work" "-u" "1000" "--gpus" "all" "-eFOO=1"
                                    "--add-host" "db:10.0.0.1" "-p" "8080:80"]}))))

(deftest env-names-the-entrypoint-or-bash-reads-are-refused-in-docker-args
  (doseq [docker-args [["-e" "AISHELL_CLAUDE_ADD_DIR=/"] ["--env" "LD_PRELOAD=/x.so"]
                       ["--env=BASH_ENV=/x"] ["-eLD_LIBRARY_PATH=/x"] ["-ie" "SHELLOPTS"]
                       ["-e" "ENV=/x"] ["-e" "BASHOPTS=x"] ["-e" "BASH_FUNC_id%%=() { :; }"]
                       ["-e=LD_AUDIT=/x"]]]
    (testing (pr-str docker-args)
      (is (= 1 (count (refused {:docker-args docker-args}))))))
  (testing "other names pass"
    (is (= [] (refused {:docker-args ["-e" "FOO=1" "--env=PATH_X=1" "-e" "LOCAL_UID=0"]})))))

(deftest env-names-the-entrypoint-or-bash-reads-are-refused-in-config-env
  (is (= [["env" "AISHELL_PLAYBOOK_LINKS"] ["env" "LD_PRELOAD"] ["env" "BASH_ENV"]]
         (refused {:env-names ["FOO" "AISHELL_PLAYBOOK_LINKS" "LD_PRELOAD" "BASH_ENV" "LOCAL_UID"]}))))

(deftest destinations-over-system-paths-are-refused-in-docker-args
  (doseq [docker-args [["-v" "/x:/etc"] ["-v/x:/usr/local/bin/entrypoint.sh"] ["--volume=vol:/lib64:ro"]
                       ["-v" "/etc"] ["--tmpfs" "/usr/local"] ["--tmpfs=/sbin:rw"]
                       ["--mount" "type=bind,src=/x,dst=/etc/ld.so.preload"]
                       ["--mount" "type=tmpfs,destination=/bin"] ["--mount=type=volume,target=/lib"]
                       ["--mount" "type=bind,\"src=/a,b\",target=/libx32"]
                       ["-v" "/x://etc"] ["-v" "/x:/tmp/../usr"] ["-v" "/x:/usr/"] ["-v" "/x:/"]]]
    (testing (pr-str docker-args)
      (is (= 1 (count (refused {:docker-args docker-args})))))))

(deftest destinations-beside-system-paths-pass
  (is (= [] (refused {:docker-args ["-v" "/x:/etcetera" "-v" "/x:/home/me/.local" "--tmpfs" "/tmp"
                                    "--mount" "type=bind,src=/x,dst=/opt/usr"]
                      :mount-destinations [["/x:/srv/bin" "/srv/bin"] ["/x" "/x"]]}))))

(deftest the-users-cache-volumes-under-usr-local-share-pass
  (is (= [] (refused {:docker-args ["--volume=weave-m2:/usr/local/share/m2"
                                    "--volume=weave-gitlibs:/usr/local/share/gitlibs"
                                    "--volume=weave-npm:$HOME/.npm"]}))))

(deftest every-mount-kind-may-sit-under-usr-local-share
  (doseq [docker-args [["-v" "/x:/usr/local/share/m2"] ["-v" "vol:/usr/local/share/m2:ro"]
                       ["-v" "/usr/local/share/m2"] ["--tmpfs" "/usr/local/share/m2"]
                       ["--mount" "type=bind,src=/x,dst=/usr/local/share/m2"]
                       ["--mount" "type=volume,src=vol,target=/usr/local/share/gitlibs"]
                       ["--mount" "type=tmpfs,destination=/usr/local/share/x"]
                       ["-v" "vol:/usr/local/share"] ["-v" "vol:/usr/local/share/"]
                       ["-v" "vol://usr/local/share//m2"]]]
    (testing (pr-str docker-args)
      (is (= [] (refused {:docker-args docker-args})))))
  (testing "config mounts, host:dest and source-only"
    (is (= [] (refused {:mount-destinations [["/x:/usr/local/share/m2" "/usr/local/share/m2"]
                                             ["/usr/local/share/fonts" "/usr/local/share/fonts"]]})))))

(deftest usr-destinations-outside-usr-local-share-are-refused
  (doseq [dest ["/usr/local/share/../bin" "/usr/local/sharefoo" "/usr/local" "/usr" "/usr/local/share/m2/../../bin"]]
    (testing dest
      (is (= 1 (count (refused {:docker-args ["-v" (str "vol:" dest)]}))))
      (is (= 1 (count (refused {:mount-destinations [[(str "/x:" dest) dest]]})))))))

(deftest config-mounts-over-system-paths-are-refused
  (is (= [["mounts" "/x:/etc"] ["mounts" "/usr/share/x"]]
         (refused {:mount-destinations [["/x:/etc" "/etc"] ["/home/me/y" "/home/me/y"]
                                        ["/usr/share/x" "/usr/share/x"]]}))))

(deftest unsafe-docker-args-lets-entrypoint-refusals-through
  (let [{:keys [error warnings]} (refuse-docker-args {:docker-args ["--entrypoint" "bash" "-e" "LD_PRELOAD=/x" "img"]
                                                      :unsafe? true})]
    (is (nil? error))
    (is (= 3 (count (re-seq #"--unsafe-docker-args let through" warnings))))))

(deftest a-mount-destination-is-read-as-docker-reads-it
  (doseq [value ["type=bind,src=/x,TARGET=/etc" "type=bind,src=/x,Dst=/etc"
                 "type=bind,src=/x,dst=/home/u/y,target=/usr/local/bin"
                 "type=bind,src=/x,target=/home/u/y\ndst=/etc"]]
    (testing (pr-str value)
      (is (= 1 (count (refused {:docker-args ["--mount" value]}))))))
  (testing "a volume name that looks like a drive letter"
    (is (= 1 (count (refused {:docker-args ["-v" "a:/etc"]}))))))

(deftest a-flag-left-without-its-value-is-refused
  (doseq [docker-args [["--hostname"] ["--cpus" "2" "-e"] ["-itv"]]]
    (testing (pr-str docker-args)
      (is (= [["docker_args" (last docker-args)]] (refused {:docker-args docker-args}))))))
