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

(defn- claude-add-dir-block
  "The entrypoint's AISHELL_CLAUDE_ADD_DIR block, from its if to its fi."
  []
  (let [s templates/entrypoint-script
        start (str/index-of s "if [ -n \"${AISHELL_CLAUDE_ADD_DIR:-}\" ]; then")
        end (str/index-of s "\nfi\n" start)]
    (subs s start (+ end 4))))

(deftest entrypoint-links-the-claude-add-dir-to-agents-skills
  (let [home (str (fs/create-temp-dir))
        add-dir (str (fs/path home "claude-playbooks"))
        id (fn [flag] (str/trim (:out (p/shell {:out :string} "id" flag))))
        run-block! (fn [env]
                     (p/shell {:out :string :err :string
                               :env (merge (env-without-sandbox-vars)
                                           {"HOME" home "USER_ID" (id "-u") "GROUP_ID" (id "-g")} env)}
                              "bash" "-euc" (claude-add-dir-block)))]
    (try
      (fs/create-dirs (fs/path home ".agents" "skills"))
      (testing "with the env var set, the folder's .claude/skills links to ~/.agents/skills"
        (run-block! {"AISHELL_CLAUDE_ADD_DIR" add-dir})
        (let [link (fs/path add-dir ".claude" "skills")]
          (is (fs/sym-link? link))
          (is (= (str (fs/path home ".agents" "skills")) (str (fs/read-link link))))))
      (testing "a second run leaves the same link"
        (run-block! {"AISHELL_CLAUDE_ADD_DIR" add-dir})
        (is (= (str (fs/path home ".agents" "skills"))
               (str (fs/read-link (fs/path add-dir ".claude" "skills"))))))
      (testing "without the env var nothing is created"
        (fs/delete-tree add-dir)
        (run-block! {})
        (is (not (fs/exists? add-dir))))
      (finally (fs/delete-tree home)))))

(defn- playbook-links-block
  "The entrypoint's AISHELL_PLAYBOOK_LINKS block, from its if to its fi."
  []
  (let [s templates/entrypoint-script
        start (str/index-of s "if [ -n \"${AISHELL_PLAYBOOK_LINKS:-}\" ]; then")
        end (str/index-of s "\nfi\n" start)]
    (subs s start (+ end 4))))

(deftest entrypoint-links-each-folder-playbook-skill-into-agents-skills
  (let [home (str (fs/create-temp-dir))
        skills (fs/path home ".agents" "skills")
        id (fn [flag] (str/trim (:out (p/shell {:out :string} "id" flag))))
        run-block! (fn [env]
                     (p/shell {:out :string :err :string
                               :env (merge (env-without-sandbox-vars) {"HOME" home "USER_ID" (id "-u") "GROUP_ID" (id "-g")} env)}
                              "bash" "-euc" (playbook-links-block)))]
    (try
      (fs/create-dirs skills)
      (testing "each <name>/<skill> becomes ~/.agents/skills/<skill>, pointing into the root bind"
        (run-block! {"AISHELL_PLAYBOOK_LINKS" "team/alpha mine/beta"})
        (is (= "/aishell/playbooks/team/skills/alpha" (str (fs/read-link (fs/path skills "alpha")))))
        (is (= "/aishell/playbooks/mine/skills/beta" (str (fs/read-link (fs/path skills "beta"))))))
      (testing "the block comes before the AISHELL_CLAUDE_ADD_DIR block"
        (is (< (str/index-of templates/entrypoint-script "AISHELL_PLAYBOOK_LINKS")
               (str/index-of templates/entrypoint-script "AISHELL_CLAUDE_ADD_DIR"))))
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
