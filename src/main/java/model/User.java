package model;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;

import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.JoinColumn;

import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.persistence.GeneratedValue;

import io.quarkus.security.jpa.Password;
import io.quarkus.security.jpa.Roles;
import io.quarkus.security.jpa.UserDefinition;
import io.quarkus.security.jpa.Username;
import model.Forum.ForumAnswer;
import model.Forum.ForumCategory;
import model.Forum.ForumPost;
import model.Forum.ForumTopic;
import model.Users.Secret;

//Validator
import jakarta.validation.constraints.NotBlank;
import org.hibernate.validator.constraints.Length;

@Entity
@Table(name = "USER", uniqueConstraints = @UniqueConstraint(
        name = "uq_user_oidc_identity", columnNames = { "oidcIssuer", "oidcSubject" }))
@UserDefinition
public class User {
    @Id
    @SequenceGenerator(name = "userSeq", sequenceName = "ZSEQ_USER_ID", allocationSize = 1, initialValue = 1)
    @GeneratedValue(generator = "userSeq")

    @Column(name = "id", unique = true)
    private Long id;

    @NotBlank(message = "Die E-Mail muss gesetzt sein.")
    @Column(name = "email", unique = true)
    private String email;

    @NotBlank(message = "Der Benutzername muss gesetzt sein.")
    @Username
    @Column(name = "userName", unique = true)
    private String userName;

    @NotBlank(message = "Das Passwort muss gesetzt sein.")
    @Length(min = 8, max = 256)
    @Password
    @Column(name = "password")
    private String password;

    @NotBlank(message = "Der Vorname muss gesetzt sein.")
    @Column(name = "firstName")
    private String firstName;

    @NotBlank(message = "Der Nachname muss gesetzt sein.")
    @Column(name = "lastName")
    private String lastName;

    @Roles
    @Column(name = "role")
    private String role;

    @Column(name = "isActive")
    private boolean isActive;

    @Column(name = "lastLogin")
    private Long lastLogin;

    @Column(name = "lastLoginIp", length = 45)
    private String lastLoginIp;

    /**
     * Last sign of activity (epoch ms): a login or a session refresh, which an open tab does
     * every few minutes. Shown as "zuletzt online" in the user management.
     */
    @Column(name = "lastSeen")
    private Long lastSeen;

    @Column(name = "lastLoginCountry", length = 100)
    private String lastLoginCountry;

    @Column(name = "regestrationDate")
    private Long regDate;

    /**
     * The day the account became Mitglied (or higher) coming from Frischling or Besucher; set by
     * {@link #setRole}. The yearly fee is first due in the year after (see {@link #owesFee}). Null for
     * accounts that were members before this was recorded: they owe the fee every year.
     */
    @Column(name = "memberSince")
    private LocalDate memberSince;

    /**
     * The day the user joined the team, set by the user on the profile ("Mitglied seit"). Null:
     * the registration date is shown instead. Only for display; the fee rules use {@link #memberSince}.
     */
    @Column(name = "joinedOn")
    private LocalDate joinedOn;

    // LAZY: an eager inverse one-to-one costs extra SELECTs for every User that is loaded
    // (forum authors, event attendees, poll voters). Quarkus' bytecode enhancement makes it truly lazy.
    @OneToOne(cascade = CascadeType.ALL, mappedBy = "userAddress", fetch = FetchType.LAZY)
    private Address address;


    @JsonIgnore
    // LAZY: only login, verification and password changes need the secret; loading it eagerly
    // read every author's password hash on each forum page.
    @OneToOne(cascade = { CascadeType.ALL }, mappedBy = "user", fetch = FetchType.LAZY)
    private Secret secret;

    @Column(name = "photoUrl")
    private String photoUrl;

    @Column(name = "backgroundUrl")
    private String backgroundUrl;

    @Column(name = "phrase")
    private String phrase;

    @Column(name = "birthday")
    private LocalDate birthday;

    @Column(name = "visitedOps")
    private Integer visitedOps;

    /** Banner on the team card, set by the user: plain text, at most {@code RIBBON_MAX} characters. */
    @Column(name = "ribbon")
    private String ribbon;

    /** Color of the banner as #rrggbb; null for the default color. */
    @Column(name = "ribbonColor", length = 7)
    private String ribbonColor;

    @JsonIgnore
    @OneToMany(mappedBy = "user", cascade = CascadeType.ALL, fetch = FetchType.LAZY, orphanRemoval = true)
    private List<YearlyFee> yearlyFees = new ArrayList<>();

    // Transient computed fields for frontend convenience
    @jakarta.persistence.Transient
    private Boolean hasPaidCurrentYear = false;

    @jakarta.persistence.Transient
    private List<Integer> paidYears = new ArrayList<>();

    /** Whether the fee of the current year is due; filled together with hasPaidCurrentYear. */
    @jakarta.persistence.Transient
    private Boolean feeDueCurrentYear;

    /** New address awaiting confirmation; only filled for the account owner's own profile. */
    @jakarta.persistence.Transient
    private String pendingEmail;

    @Column(name = "canCreateCategory", columnDefinition = "boolean default false")
    private Boolean canCreateCategory = false;

    @Column(name = "isBlocked", columnDefinition = "boolean default false")
    private Boolean isBlocked = false;

    /** Immutable OIDC identity (issuer + subject) this account is bound to. */
    @JsonIgnore
    @Column(name = "oidcIssuer", length = 512)
    private String oidcIssuer;

    @JsonIgnore
    @Column(name = "oidcSubject", length = 255)
    private String oidcSubject;

    /**
     * Incremented whenever all locally issued JWTs of this account must stop
     * working (logout, password change/reset). Tokens carry the version they
     * were issued with and are rejected once it no longer matches.
     */
    @JsonIgnore
    @Column(name = "tokenVersion", nullable = false, columnDefinition = "integer default 0")
    private Integer tokenVersion = 0;

    @jakarta.persistence.Transient
    private Long eventsAttended = 0L;

    /** Events attended (YES) per year; only filled for the profile statistics. */
    @jakarta.persistence.Transient
    private java.util.Map<Integer, Long> eventsAttendedByYear;

    /** One attended event in the profile statistics; {@code date} is the ISO day of the event. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record AttendedEvent(Long id, String title, String date) { }

    /** Events attended (YES), newest first; only filled for the profile statistics. */
    @jakarta.persistence.Transient
    private List<AttendedEvent> attendedEvents;

    @jakarta.persistence.Transient
    private Long forumPostCount = 0L;

    @jakarta.persistence.Transient
    private Long forumAnswerCount = 0L;

    @jakarta.persistence.Transient
    private Long forumTopicCount = 0L;

    @jakarta.persistence.Transient
    private Long forumCategoryCount = 0L;

    @jakarta.persistence.Transient
    private Long lastForumActivity = null;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "mentor_id")
    private User mentor;

    @JsonIgnore
    @OneToMany(mappedBy = "mentor", fetch = FetchType.LAZY)
    private List<User> mentees = new ArrayList<>();

    @OneToMany(mappedBy = "user", cascade = { CascadeType.ALL }, fetch = FetchType.LAZY)
    private List<Phone> phones = new ArrayList<>();

    @OneToMany(mappedBy = "creator", cascade = { CascadeType.PERSIST, CascadeType.MERGE, CascadeType.REFRESH, CascadeType.DETACH }, fetch = FetchType.LAZY)
    private List<ForumCategory> categories = new ArrayList<>();

    @OneToMany(mappedBy = "creator", cascade = { CascadeType.PERSIST, CascadeType.MERGE, CascadeType.REFRESH, CascadeType.DETACH }, fetch = FetchType.LAZY)
    private List<ForumTopic> topics = new ArrayList<>();

    @OneToMany(mappedBy = "creator", cascade = { CascadeType.PERSIST, CascadeType.MERGE, CascadeType.REFRESH, CascadeType.DETACH }, fetch = FetchType.LAZY)
    private List<ForumPost> posts = new ArrayList<>();

    @OneToMany(mappedBy = "editor", cascade = { CascadeType.PERSIST, CascadeType.MERGE, CascadeType.REFRESH, CascadeType.DETACH }, fetch = FetchType.LAZY)
    private List<ForumPost> editedPosts = new ArrayList<>();

    @OneToMany(mappedBy = "creator", cascade = { CascadeType.PERSIST, CascadeType.MERGE, CascadeType.REFRESH, CascadeType.DETACH }, fetch = FetchType.LAZY)
    private List<ForumAnswer> answers = new ArrayList<>();

    @OneToMany(mappedBy = "editor", cascade = { CascadeType.PERSIST, CascadeType.MERGE, CascadeType.REFRESH, CascadeType.DETACH }, fetch = FetchType.LAZY)
    private List<ForumPost> editedAnswers = new ArrayList<>();

    /** Jackson 3 would otherwise bind JSON through the convenience constructor. */
    @com.fasterxml.jackson.annotation.JsonCreator
    public User() {

    }

    public void setAnswers(List<ForumAnswer> answers) {
        this.answers = answers;
    }

    public User(String email, String userName, String password, String firstName, String lastName, String role,
            Boolean isActive) {
        this.email = email;
        this.userName = userName;
        this.password = tools.PasswordHasher.hash(password);
        this.firstName = firstName;
        this.lastName = lastName;
        this.role = role;
        this.isActive = isActive;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getUserName() {
        return userName;
    }

    public void setUserName(String username) {
        this.userName = username;
    }

    /** Accepted from requests (login, profile update), never written to a response. */
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getFirstName() {
        return firstName;
    }

    public void setFirstName(String firstName) {
        this.firstName = firstName;
    }

    public String getLastName() {
        return lastName;
    }

    public void setLastName(String lastName) {
        this.lastName = lastName;
    }

    public String getRole() {
        return role;
    }

    /**
     * Changes the role. The first move up from Frischling or Besucher to Mitglied or higher records
     * today as {@link #memberSince}: the running year is then free and the fee is first due next year.
     * Someone who was a member before keeps that date, so a short demotion frees nobody from the fee.
     * Hibernate fills the field directly, so loading an account never counts as a change.
     */
    public void setRole(String role) {
        if (this.role != null && role != null && this.memberSince == null) {
            if (paysFee(this.role) && !paysFee(role)) {
                this.memberSince = earlierMemberDate();
            } else if (!paysFee(this.role) && paysFee(role)) {
                this.memberSince = tools.Time.today();
            }
        }
        this.role = role;
    }

    /**
     * Date for a member from before {@link #memberSince} was recorded: the registration, but at the
     * latest the end of last year, because such an account already owes the running year.
     */
    private LocalDate earlierMemberDate() {
        LocalDate lastYear = LocalDate.of(tools.Time.today().getYear() - 1, 12, 31);
        if (regDate == null) return lastYear;
        LocalDate registered = java.time.Instant.ofEpochMilli(regDate).atZone(tools.Time.ZONE).toLocalDate();
        return registered.isBefore(lastYear) ? registered : lastYear;
    }

    /** Roles that owe the yearly fee. Frischlinge and Besucher do not pay. */
    public static final List<String> FEE_ROLES = List.of(
            model.Users.Roles.MEMBER, model.Users.Roles.ALDERMEN, model.Users.Roles.ADMIN);

    public static boolean paysFee(String role) {
        return FEE_ROLES.contains(role);
    }

    /** Whether this account owes the fee of {@code year}: a paying role, and not the year it became a member. */
    public boolean owesFee(int year) {
        return paysFee(role) && (memberSince == null || year > memberSince.getYear());
    }

    public LocalDate getMemberSince() {
        return memberSince;
    }

    public void setMemberSince(LocalDate memberSince) {
        this.memberSince = memberSince;
    }

    public LocalDate getJoinedOn() {
        return joinedOn;
    }

    public void setJoinedOn(LocalDate joinedOn) {
        this.joinedOn = joinedOn;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public Address getAddress() {
        return address;
    }

    public void setAddress(Address address) {
        this.address = address;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<Phone> getPhones() {
        return this.phones;
    }

    public void setPhones(List<Phone> phones) {
        this.phones = phones;

    }

    public void removePhone(Phone phone) {
        getPhones().remove(phone);
    }

    public void setActive(boolean isActive) {
        this.isActive = isActive;
    }

    public void setIsActive(boolean isActive) {
        this.isActive = isActive;
    }

    public Long getLastLogin() {
        return lastLogin;
    }

    public void setLastLogin(Long lastLogin) {
        this.lastLogin = lastLogin;
    }

    public Long getLastSeen() {
        return lastSeen;
    }

    public void setLastSeen(Long lastSeen) {
        this.lastSeen = lastSeen;
    }

    public String getLastLoginIp() {
        return lastLoginIp;
    }

    public void setLastLoginIp(String lastLoginIp) {
        this.lastLoginIp = lastLoginIp;
    }

    public String getLastLoginCountry() {
        return lastLoginCountry;
    }

    public void setLastLoginCountry(String lastLoginCountry) {
        this.lastLoginCountry = lastLoginCountry;
    }

    public Long getRegDate() {
        return regDate;
    }

    public void setRegDate(Long regDate) {
        this.regDate = regDate;
    }

    public boolean isActive() {
        return isActive;
    }

    public boolean getIsActive() {
        return isActive;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<ForumCategory> getCategories() {
        return categories;
    }

    public void setCategories(List<ForumCategory> categories) {
        this.categories = categories;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<ForumTopic> getTopics() {
        return topics;
    }

    public void setTopics(List<ForumTopic> topics) {
        this.topics = topics;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<ForumPost> getEditedPosts() {
        return editedPosts;
    }

    public void setEditedPosts(List<ForumPost> editedPosts) {
        this.editedPosts = editedPosts;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<ForumPost> getEditedAnswers() {
        return editedAnswers;
    }

    public void setEditedAnswers(List<ForumPost> editedAnswers) {
        this.editedAnswers = editedAnswers;
    }

    public Long getForumPostCount() {
        return forumPostCount;
    }

    public void setForumPostCount(Long forumPostCount) {
        this.forumPostCount = forumPostCount;
    }

    public Long getForumAnswerCount() {
        return forumAnswerCount;
    }

    public void setForumAnswerCount(Long forumAnswerCount) {
        this.forumAnswerCount = forumAnswerCount;
    }

    public Long getForumTopicCount() {
        return forumTopicCount;
    }

    public void setForumTopicCount(Long forumTopicCount) {
        this.forumTopicCount = forumTopicCount;
    }

    public Long getForumCategoryCount() {
        return forumCategoryCount;
    }

    public void setForumCategoryCount(Long forumCategoryCount) {
        this.forumCategoryCount = forumCategoryCount;
    }

    public Long getLastForumActivity() {
        return lastForumActivity;
    }

    public void setLastForumActivity(Long lastForumActivity) {
        this.lastForumActivity = lastForumActivity;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<ForumPost> getPosts() {
        return posts;
    }

    public void setPosts(List<ForumPost> posts) {
        this.posts = posts;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<ForumAnswer> getAnswers() {
        return answers;
    }

    @JsonIgnore
    public Secret getSecret() {
        return secret;
    }

    @JsonIgnore
    public void setSecret(Secret secret) {
        this.secret = secret;
    }

    public String getPhotoUrl() {
        return photoUrl;
    }

    public void setPhotoUrl(String photoUrl) {
        this.photoUrl = photoUrl;
    }

    public String getBackgroundUrl() {
        return backgroundUrl;
    }

    public void setBackgroundUrl(String backgroundUrl) {
        this.backgroundUrl = backgroundUrl;
    }

    public String getPhrase() {
        return phrase;
    }

    public void setPhrase(String phrase) {
        this.phrase = phrase;
    }

    public LocalDate getBirthday() {
        return birthday;
    }

    public void setBirthday(LocalDate birthday) {
        this.birthday = birthday;
    }

    public Integer getVisitedOps() {
        return visitedOps;
    }

    public void setVisitedOps(Integer visitedOps) {
        this.visitedOps = visitedOps;
    }

    public String getRibbon() {
        return ribbon;
    }

    public void setRibbon(String ribbon) {
        this.ribbon = ribbon;
    }

    public String getRibbonColor() {
        return ribbonColor;
    }

    public void setRibbonColor(String ribbonColor) {
        this.ribbonColor = ribbonColor;
    }

    public Boolean getYearlyFeePaid() {
        return hasPaidCurrentYear != null ? hasPaidCurrentYear : false;
    }

    public void setYearlyFeePaid(Boolean yearlyFeePaid) {
        this.hasPaidCurrentYear = yearlyFeePaid;
    }

    public List<YearlyFee> getYearlyFees() {
        return yearlyFees;
    }

    public void setYearlyFees(List<YearlyFee> yearlyFees) {
        this.yearlyFees = yearlyFees;
    }

    public Boolean getHasPaidCurrentYear() {
        return hasPaidCurrentYear != null ? hasPaidCurrentYear : false;
    }

    public void setHasPaidCurrentYear(Boolean hasPaidCurrentYear) {
        this.hasPaidCurrentYear = hasPaidCurrentYear;
    }

    public List<Integer> getPaidYears() {
        return paidYears;
    }

    public void setPaidYears(List<Integer> paidYears) {
        this.paidYears = paidYears;
    }

    public Boolean getFeeDueCurrentYear() {
        return feeDueCurrentYear;
    }

    public void setFeeDueCurrentYear(Boolean feeDueCurrentYear) {
        this.feeDueCurrentYear = feeDueCurrentYear;
    }

    public Boolean getCanCreateCategory() {
        return canCreateCategory != null ? canCreateCategory : false;
    }

    public void setCanCreateCategory(Boolean canCreateCategory) {
        this.canCreateCategory = canCreateCategory;
    }

    public Boolean getIsBlocked() {
        return isBlocked != null ? isBlocked : false;
    }

    public void setIsBlocked(Boolean isBlocked) {
        this.isBlocked = isBlocked;
    }

    @JsonIgnore
    public String getOidcIssuer() {
        return oidcIssuer;
    }

    public void setOidcIssuer(String oidcIssuer) {
        this.oidcIssuer = oidcIssuer;
    }

    @JsonIgnore
    public String getOidcSubject() {
        return oidcSubject;
    }

    public void setOidcSubject(String oidcSubject) {
        this.oidcSubject = oidcSubject;
    }

    @JsonIgnore
    public int getTokenVersion() {
        return tokenVersion != null ? tokenVersion : 0;
    }

    public void setTokenVersion(Integer tokenVersion) {
        this.tokenVersion = tokenVersion;
    }

    /** True when the account is bound to an Authentik identity; Authentik then owns its role. */
    public boolean isOidcLinked() {
        return oidcSubject != null;
    }

    public String getPendingEmail() {
        return pendingEmail;
    }

    public void setPendingEmail(String pendingEmail) {
        this.pendingEmail = pendingEmail;
    }

    /** Invalidates every local JWT issued for this account so far. */
    public void revokeTokens() {
        this.tokenVersion = getTokenVersion() + 1;
    }

    public java.util.Map<Integer, Long> getEventsAttendedByYear() {
        return eventsAttendedByYear;
    }

    public void setEventsAttendedByYear(java.util.Map<Integer, Long> eventsAttendedByYear) {
        this.eventsAttendedByYear = eventsAttendedByYear;
    }

    public List<AttendedEvent> getAttendedEvents() {
        return attendedEvents;
    }

    public void setAttendedEvents(List<AttendedEvent> attendedEvents) {
        this.attendedEvents = attendedEvents;
    }

    public Long getEventsAttended() {
        return eventsAttended;
    }

    public void setEventsAttended(Long eventsAttended) {
        this.eventsAttended = eventsAttended;
    }

    @JsonIgnore
    public User getMentor() {
        return mentor;
    }

    @JsonIgnore
    public void setMentor(User mentor) {
        this.mentor = mentor;
    }

    @JsonIgnore
    public List<User> getMentees() {
        return mentees;
    }

    @JsonIgnore
    public void setMentees(List<User> mentees) {
        this.mentees = mentees;
    }

    @JsonIgnore
    public String getMentorName() {
        return mentor != null ? mentor.getUserName() : null;
    }

    @JsonIgnore
    public List<String> getMentorOf() {
        List<String> list = new ArrayList<>();
        if (mentees != null) {
            for (User m : mentees) {
                list.add(m.getUserName());
            }
        }
        return list;
    }

    @Override
    public String toString() {
        return "User [address=" + address + ", forumPostCount=" + forumPostCount + ", forumAnswerCount=" + forumAnswerCount + ", answers=" + answers
                + ", categories=" + categories + ", editedAnswers=" + editedAnswers + ", editedPosts=" + editedPosts
                + ", email=" + email + ", firstName=" + firstName + ", id=" + id + ", isActive=" + isActive
                + ", lastLogin=" + lastLogin + ", lastName=" + lastName + ", password=[REDACTED], phones="
                + phones + ", posts=" + posts + ", regDate=" + regDate + ", role=" + role + ", topics=" + topics
                + ", userName=" + userName + "]";
    }
}
