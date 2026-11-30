(ns aishell.playbook-test
  (:require [clojure.test :refer [deftest is testing]]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [aishell.playbook :as playbook]
            [aishell.util :as util]))

(defn- temp-dir [] (str (fs/create-temp-dir)))

(defn- write-skill!
  "Create skills/<folder>/SKILL.md under playbook-dir with `content`."
  [playbook-dir folder content]
  (let [dir (fs/path playbook-dir "skills" folder)]
    (fs/create-dirs dir)
    (spit (str (fs/path dir "SKILL.md")) content)
    (str dir)))

(defn- skill-md [name]
  (str "---\nname: " name "\ndescription: test skill\n---\n\nBody.\n"))

(defn- resolve-in
  "Resolve `config` with HOME and the project folder pointed at temp dirs."
  [config home project]
  (with-redefs [util/get-home (constantly home)]
    (playbook/resolve config project home)))

(deftest a-missing-folder-is-an-error-naming-the-playbook
  (let [home (temp-dir) project (temp-dir)]
    (try
      (let [{:keys [errors skills]} (resolve-in {:playbooks ["./gone"]} home project)]
        (is (empty? skills))
        (is (= 1 (count errors)))
        (is (str/includes? (first errors) "./gone"))
        (is (str/includes? (first errors) "not found")))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-skill-folder-without-skill-md-is-an-error-naming-the-skill
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))]
    (try
      (fs/create-dirs (fs/path pb "skills" "lonely"))
      (let [{:keys [errors skills]} (resolve-in {:playbooks ["pb"]} home project)]
        (is (empty? skills))
        (is (= 1 (count errors)))
        (is (str/includes? (first errors) "pb"))
        (is (str/includes? (first errors) "lonely"))
        (is (str/includes? (first errors) "no SKILL.md")))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-skill-md-without-name-is-an-error-naming-the-skill
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))]
    (try
      (write-skill! pb "nameless" "---\ndescription: no name\n---\n")
      (write-skill! pb "bare" "No frontmatter at all.\n")
      (let [{:keys [errors skills]} (resolve-in {:playbooks ["pb"]} home project)]
        (is (empty? skills))
        (is (= 2 (count errors)))
        (is (some #(and (str/includes? % "nameless") (str/includes? % "no name")) errors))
        (is (some #(and (str/includes? % "bare") (str/includes? % "no name")) errors)))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-skill-md-whose-name-differs-from-its-folder-is-an-error
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))]
    (try
      (write-skill! pb "folder-name" (skill-md "other-name"))
      (let [{:keys [errors skills]} (resolve-in {:playbooks ["pb"]} home project)]
        (is (empty? skills))
        (is (= 1 (count errors)))
        (is (str/includes? (first errors) "folder-name"))
        (is (str/includes? (first errors) "other-name")))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-folder-playbook-lists-its-skills
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))]
    (try
      (let [a (write-skill! pb "alpha" (skill-md "alpha"))
            b (write-skill! pb "beta" (skill-md "beta"))]
        (spit (str (fs/path pb "skills" "README.md")) "not a Skill")
        (testing "a relative path resolves against the project folder; files in skills/ are not Skills"
          (is (= {:errors [] :host-dirs []
                  :skills [{:playbook "pb" :name "alpha" :host-path a}
                           {:playbook "pb" :name "beta" :host-path b}]}
                 (select-keys (resolve-in {:playbooks ["pb"]} home project)
                              [:errors :host-dirs :skills]))))
        (testing "~ expands to the home folder"
          (let [hpb (str (fs/path home "mine"))
                c (write-skill! hpb "gamma" (skill-md "gamma"))]
            (is (= [{:playbook "~/mine" :name "gamma" :host-path c}]
                   (:skills (resolve-in {:playbooks ["~/mine"]} home project))))))
        (testing "an absolute path is used as written"
          (is (= ["alpha" "beta"]
                 (mapv :name (:skills (resolve-in {:playbooks [pb]} home project)))))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest no-playbooks-means-an-empty-plan
  (let [home (temp-dir) project (temp-dir)]
    (try
      (doseq [config [nil {} {:playbooks []}]]
        (let [plan (resolve-in config home project)]
          (is (= [] (:skills plan)))
          (is (= [] (:errors plan)))
          (is (= [] (:host-dirs plan)))
          (is (nil? (playbook/claude-add-dir plan)))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest claude-add-dir-is-set-only-when-the-plan-has-skills
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))]
    (try
      (write-skill! pb "alpha" (skill-md "alpha"))
      (is (= "/aishell/claude-playbooks"
             (playbook/claude-add-dir (resolve-in {:playbooks ["pb"]} home project))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(defn- host-dirs-for
  "The plan's :host-dirs for the Playbook pb under `project` and `mounts`."
  [home project mounts]
  (:host-dirs (resolve-in {:playbooks ["pb"] :mounts mounts} home project)))

(deftest host-dirs-follow-the-deepest-covering-bind
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))
        agents (str (fs/path home ".agents"))
        skills (str (fs/path home ".agents" "skills"))]
    (try
      (write-skill! pb "alpha" (skill-md "alpha"))
      (testing "a bind of the whole home with no ~/.agents"
        (is (= [skills] (host-dirs-for home project ["~"]))))
      (fs/create-dirs agents)
      (testing "a bind of ~/.agents with no skills/"
        (is (= [skills] (host-dirs-for home project ["~/.agents"]))))
      (testing "a read-only bind written as source:dest:ro"
        (is (= [skills] (host-dirs-for home project [(str agents ":" agents ":ro")]))))
      (testing "binds of both home and ~/.agents: the ~/.agents bind is used"
        (let [other (temp-dir)]
          (try
            (is (= [(str (fs/path other "skills"))]
                   (host-dirs-for home project ["~" (str other ":" agents)])))
            (finally (fs/delete-tree other)))))
      (testing "a bind elsewhere covers nothing"
        (is (= [] (host-dirs-for home project [(str project ":/data")]))))
      (testing "a mounts source that does not exist is skipped, as build-mount-args skips it"
        (is (= [] (host-dirs-for home project [(str (fs/path home "nope") ":" agents)]))))
      (fs/create-dirs skills)
      (testing "an existing skills/ needs nothing"
        (is (= [] (host-dirs-for home project ["~/.agents"])))
        (is (= [] (host-dirs-for home project ["~/.agents/skills"]))))
      (testing "no Skills means no host folders, even with a covering bind"
        (fs/delete-tree skills)
        (is (= [] (:host-dirs (resolve-in {:mounts ["~/.agents"]} home project)))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))


(deftest global-entries-anchor-at-the-global-config-folder
  (let [home (temp-dir)]
    (try
      (with-redefs [util/get-home (constantly home)]
        (is (= ["/cfg/mine" "/abs/pb" "~/pb" "$HOME/x" "https://x/y.git#abc" "/cfg/a"]
               (playbook/anchor-global-entries ["mine" "/abs/pb" "~/pb" "$HOME/x" "https://x/y.git#abc" "./a"]
                                               "/cfg"))))
      (finally (fs/delete-tree home)))))

(deftest an-unreadable-skill-md-is-an-error-naming-the-skill
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))
        dir (write-skill! pb "locked" (skill-md "locked"))
        md (fs/path dir "SKILL.md")]
    (try
      (fs/set-posix-file-permissions md "---------")
      (when-not (fs/readable? md)
        (let [{:keys [errors skills]} (resolve-in {:playbooks ["pb"]} home project)]
          (is (empty? skills))
          (is (some #(and (str/includes? % "locked") (str/includes? % "cannot read SKILL.md")) errors))))
      (finally
        (fs/set-posix-file-permissions md "rw-------")
        (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-covering-bind-matches-despite-dot-segments-and-extra-slashes
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))
        agents (str (fs/path home ".agents"))]
    (try
      (write-skill! pb "alpha" (skill-md "alpha"))
      (fs/create-dirs agents)
      (doseq [dest [(str home "/./.agents") (str home "//.agents") (str home "/.agents/")]]
        (is (= [(str (fs/path agents "skills"))] (host-dirs-for home project [(str agents ":" dest)])) dest))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))
