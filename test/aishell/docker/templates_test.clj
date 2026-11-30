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
                         :extra-env (merge {"HOME" home "USER_ID" (id "-u") "GROUP_ID" (id "-g")} env)}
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
