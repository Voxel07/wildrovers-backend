package orm.Forum;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** Like/dislike rules shared by posts and answers: one vote per user. */
final class ForumVotes {
    private ForumVotes() { }

    /** The user's vote after voting ("LIKE", "DISLIKE" or null) and how the counters move. */
    record Change(String myVote, long likes, long dislikes) { }

    /** Voting the same type again removes the vote, the other type switches it. */
    static Change change(String previous, String type) {
        boolean again = type.equals(previous);
        long chosen = again ? -1 : 1;
        long other = previous != null && !again ? -1 : 0;
        boolean like = "LIKE".equals(type);
        return new Change(again ? null : type, like ? chosen : other, like ? other : chosen);
    }

    static ObjectNode result(long likes, long dislikes, String myVote) {
        ObjectNode result = JsonNodeFactory.instance.objectNode()
                .put("likes", likes)
                .put("dislikes", dislikes);
        if (myVote != null) result.put("myVote", myVote);
        else result.putNull("myVote");
        return result;
    }
}
